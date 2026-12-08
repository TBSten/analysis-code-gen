package me.tbsten.analysis.code.gen.e2e.cli

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.maps.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.tbsten.analysis.code.gen.e2e.support.Fixture
import me.tbsten.analysis.code.gen.e2e.support.FixtureProject
import me.tbsten.analysis.code.gen.e2e.support.contentsByPath
import me.tbsten.analysis.code.gen.e2e.support.fixtureProject
import me.tbsten.analysis.code.gen.testfoundation.DiffSpec
import me.tbsten.analysis.code.gen.testfoundation.E2ESpec
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import me.tbsten.analysis.code.gen.testfoundation.UnitSpec
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

// 5.22 CLI（CLI）。コマンドの形・終了コード・診断の書式は ADR-040。CLI は公開関数を持たないので、サブプロセスで流す
// 比べる相手は Gradle（F-*）が実際にエンジンへ渡したモデル（<workDir>/project-model.json、--info でパスが出る）

private const val CLI_MAIN = "me.tbsten.analysis.code.gen.cli.MainKt"

private val json = Json { prettyPrint = true }

/** CLI を動かす classpath。e2e-tests のビルドが `:analysis-code-gen-cli` の実行時 classpath を渡す（ADR-040）。 */
private val cliClasspath: String
    get() =
        System.getProperty("acg.cli.classpath")?.takeIf { it.isNotBlank() }
            ?: error("system property acg.cli.classpath が無い（e2e-tests のビルドが :analysis-code-gen-cli の実行時 classpath を渡す。ADR-040）")

private data class CliRun(val exitCode: Int, val stdout: String, val stderr: String) {
    val stderrLines: List<String> get() = stderr.lines().filter { it.isNotBlank() }
}

private fun runCli(vararg args: String): CliRun {
    val java = File(System.getProperty("java.home"), "bin/java").absolutePath
    val builder = ProcessBuilder(listOf(java, "-cp", cliClasspath, CLI_MAIN) + args)
    // JVM が環境変数のオプションを拾うと stderr に "Picked up ..." が 1 行出て、診断の行数・内容の比較が環境で揺れる。CLI の出力だけを見る
    builder.environment().keys.removeAll(setOf("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"))
    val process = builder.start()
    // 片方のパイプが詰まって止まらないよう、標準出力と標準エラーを並行して読む
    val out = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().readText() }
    val err = CompletableFuture.supplyAsync { process.errorStream.bufferedReader().readText() }
    check(process.waitFor(10, TimeUnit.MINUTES)) { "CLI が 10 分で終わらない: ${args.toList()}" }
    return CliRun(process.exitValue(), out.get(), err.get())
}

private val MODEL_LINE = Regex("""analysisCodeGen\[([^\]]+)]: model=(.+)$""", RegexOption.MULTILINE)

/** Gradle がエンジンに渡したモデル 1 つ（実行単位ごと）。 */
private class GradleModel(val unit: String, val file: File) {
    val root: JsonObject = Json.parseToJsonElement(file.readText()).jsonObject
    val rootDir: File get() = File(root.str("rootDir"))

    fun unitObject(name: String = unit): JsonObject =
        root
            .getValue("units")
            .jsonArray
            .map { it.jsonObject }
            .single { it.str("name") == name }

    /** Gradle が書いた生成物（`kotlin/…`・`java/…`・`resources/…` → 中身）。 */
    fun gradleOutputs(): Map<String, String> = outputsOf(unitObject().getValue("outputDirs").jsonObject, rootDir)
}

private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

private fun outputsOf(
    outputDirs: JsonObject,
    rootDir: File,
): Map<String, String> =
    listOf("kotlin", "java", "resources")
        .flatMap { kind ->
            val dir = File(outputDirs.str(kind)).let { if (it.isAbsolute) it else rootDir.resolve(it.path) }
            dir.contentsByPath().map { (path, content) -> "$kind/$path" to content }
        }.toMap()
        .toSortedMap()

/** フィクスチャを Native で [tasks] までビルドし、--info に出たモデルを実行単位ごとに集める。 */
private fun FixtureProject.buildAndCaptureModels(vararg tasks: String): List<GradleModel> {
    val output = build(*tasks, "--info").output
    val models = MODEL_LINE.findAll(output).map { GradleModel(it.groupValues[1], File(it.groupValues[2].trim())) }.toList()
    withClue("--info に analysisCodeGen[<unit>]: model=<パス> が出ていない（ADR-040）") { models.shouldNotBeEmpty() }
    return models.distinctBy { it.unit }
}

/**
 * [model] の出力先（outputDirs・stagingDir・cacheDir）だけを [into] に向け、[edit] で手を加えた JSON を書く。
 * Gradle の出力を上書きしないためと、CLI の出力だけを読むため。
 */
private fun GradleModel.rewritten(
    into: File,
    edit: (JsonObject) -> JsonObject = { it },
): Pair<File, JsonObject> {
    val units =
        root.getValue("units").jsonArray.map { u ->
            val o = u.jsonObject
            val name = o.str("name")
            JsonObject(
                o +
                    mapOf(
                        "outputDirs" to
                            JsonObject(
                                listOf("kotlin", "java", "resources").associateWith {
                                    JsonPrimitive(into.resolve("$name/out/$it").absolutePath)
                                },
                            ),
                        "stagingDir" to JsonPrimitive(into.resolve("$name/staging").absolutePath),
                        "cacheDir" to JsonPrimitive(into.resolve("$name/cache").absolutePath),
                    ),
            )
        }
    val edited = edit(JsonObject(root + ("units" to JsonArray(units))))
    into.mkdirs()
    val file = into.resolve("project-model.json").apply { writeText(json.encodeToString(JsonElement.serializer(), edited)) }
    return file to edited
}

private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

/**
 * Gradle が実行単位ごとに書く単位 1 つぶんのモデルを、1 つのモデルにまとめる（SourceSet・Compilation・単位を名前で重ならないように足す）。
 * CLI が複数の単位を 1 回で流す入力（CLI-04・05）。
 */
private fun mergedModel(models: List<GradleModel>): GradleModel {
    fun merged(key: String): JsonArray =
        JsonArray(models.flatMap { it.root.getValue(key).jsonArray }.distinctBy { it.jsonObject.str("name") })
    val root =
        JsonObject(
            models.first().root +
                mapOf("sourceSets" to merged("sourceSets"), "compilations" to merged("compilations"), "units" to merged("units")),
        )
    val dir = tempDir("acg-cli-merged")
    val file = dir.resolve("merged-model.json").apply { writeText(json.encodeToString(JsonElement.serializer(), root)) }
    return GradleModel(models.first().unit, file)
}

/** CLI の出力を、Gradle が同じ単位に出したものと比べる。 */
private fun GradleModel.cliOutputShouldMatchGradle() {
    val expected = gradleOutputs()
    val dir = tempDir("acg-cli")
    val (modelFile, edited) = rewritten(dir)
    val run = runCli("generate", "--model", modelFile.absolutePath, "--unit", unit)
    withClue("unit=$unit\nstdout:\n${run.stdout}\nstderr:\n${run.stderr}") {
        run.exitCode shouldBe 0
        val actual =
            outputsOf(
                edited
                    .getValue("units")
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it.str("name") == unit }
                    .getValue("outputDirs")
                    .jsonObject,
                rootDir,
            )
        // 不一致のとき読めるよう、パスの一覧 → ファイルごとの順に比べる
        actual.keys shouldBe expected.keys
        expected.forEach { (path, content) -> withClue(path) { actual[path] shouldBe content } }
    }
}

class CliDiffTest : DiffSpec({
    case(
        "CLI-01",
        "JVM のプロジェクトモデル（JSON）を渡して CLI で生成すると、Gradle の生成物と一致する",
    ) {
        val project = fixtureProject(Fixture.JVM)
        val models = project.buildAndCaptureModels("compileKotlin")
        models.map { it.unit } shouldContainAll listOf("main")
        models.single { it.unit == "main" }.gradleOutputs().shouldNotBeEmpty()
        models.forEach { it.cliOutputShouldMatchGradle() }
    }

    case(
        "CLI-04",
        "複数の実行単位（KMP の commonMain と jvmMain）を 1 回の呼び出しで生成でき、単位ごとの生成物が Gradle と一致し、モデルの順に出る",
    ) {
        // 候補 CB-9（ADR-169）。--unit を繰り返して指定し、同じ単位を 2 回書いても 1 回だけ流す（ADR-040 の selectUnits）
        val project = fixtureProject(Fixture.KMP)
        val models = project.buildAndCaptureModels("compileKotlinJvm")
        val dir = tempDir("acg-cli-04")
        val merged = mergedModel(models)
        val (modelFile, edited) = merged.rewritten(dir)
        val run =
            runCli(
                "generate",
                "--model",
                modelFile.absolutePath,
                "--unit",
                "commonMain",
                "--unit",
                "jvmMain",
                "--unit",
                "commonMain",
                "--format",
                "json",
            )
        withClue("stdout:\n${run.stdout}\nstderr:\n${run.stderr}") {
            run.exitCode shouldBe 0
            val root = Json.parseToJsonElement(run.stdout).jsonObject
            val units = root.getValue("units").jsonArray.map { it.jsonObject }
            units.map { it.str("name") } shouldBe listOf("commonMain", "jvmMain")
            units.forEach { it.getValue("success").jsonPrimitive.boolean shouldBe true }
            // どちらの単位の生成物も、Gradle が同じ単位に出したものと同じ
            listOf("commonMain", "jvmMain").forEach { unit ->
                val expected = models.single { it.unit == unit }.gradleOutputs()
                val actual =
                    outputsOf(
                        edited
                            .getValue(
                                "units",
                            ).jsonArray
                            .map { it.jsonObject }
                            .single { it.str("name") == unit }
                            .getValue("outputDirs")
                            .jsonObject,
                        merged.rootDir,
                    )
                withClue(unit) {
                    actual.keys shouldBe expected.keys
                    expected.forEach { (path, content) -> withClue(path) { actual[path] shouldBe content } }
                }
            }
        }
    }
})

class CliIntegrationTest : IntegrationSpec({
    case("CLI-02", "KMP のプロジェクトモデルでも CLI で生成できる") {
        // Linux で組める JVM 側まで（commonMain の SourceSet 単位と jvmMain の Compilation 単位）。iOS は mac の夜間で KMP-* が見る
        val project = fixtureProject(Fixture.KMP)
        val models = project.buildAndCaptureModels("compileKotlinJvm")
        models.map { it.unit } shouldContainAll listOf("commonMain", "jvmMain")
        models.forEach { it.cliOutputShouldMatchGradle() }
    }
})

/** F-JVM の main のモデル。CLI-03 のうちモデルが要るものは、これを書き換えて作る。 */
private fun jvmMainModel(): GradleModel = fixtureProject(Fixture.JVM).buildAndCaptureModels("compileKotlin").single { it.unit == "main" }

private val SUMMARY = Regex("""^analysisCodeGen: (\d+)/(\d+) units, (\d+) files, (\d+) errors, (\d+) warnings$""")

private fun JsonObject.withUnitEdited(
    unit: String,
    edit: (JsonObject) -> JsonObject,
): JsonObject =
    JsonObject(
        this +
            (
                "units" to
                    JsonArray(
                        getValue("units").jsonArray.map { u -> u.jsonObject.let { if (it.str("name") == unit) edit(it) else it } },
                    )
            ),
    )

class CliUnitTest : UnitSpec({
    case("CLI-03", "終了コードと診断の出力形式が仕様どおり（入力の誤りは 2）") {
        val dir = tempDir("acg-cli-03")

        // 引数の誤り: 使い方を出して 2
        runCli().let { r ->
            r.exitCode shouldBe 2
            r.stderr shouldContain "Usage:"
        }
        runCli("generate").let { r ->
            r.exitCode shouldBe 2
            r.stderr shouldContain "--model"
        }

        // モデルが無い・JSON として不正: 1 行目に原因（パス）を出して 2
        val missing = dir.resolve("missing.json")
        runCli("generate", "--model", missing.absolutePath).let { r ->
            r.exitCode shouldBe 2
            r.stderrLines.first() shouldContain missing.absolutePath
        }
        val broken = dir.resolve("broken.json").apply { writeText("{ not json") }
        runCli("generate", "--model", broken.absolutePath).let { r ->
            r.exitCode shouldBe 2
            r.stderrLines.first() shouldContain broken.absolutePath
        }

        val model = jvmMainModel()

        // 対応しない schemaVersion: 版を出して 2
        val (future, _) = model.rewritten(dir.resolve("future")) { JsonObject(it + ("schemaVersion" to JsonPrimitive(999))) }
        runCli("generate", "--model", future.absolutePath).let { r ->
            r.exitCode shouldBe 2
            r.stderrLines.first() shouldContain "schemaVersion"
            r.stderrLines.first() shouldContain "999"
        }

        // 無い実行単位: 実在する単位名を並べて 2
        val (ok, okJson) = model.rewritten(dir.resolve("ok"))
        runCli("generate", "--model", ok.absolutePath, "--unit", "noSuchUnit").let { r ->
            r.exitCode shouldBe 2
            r.stderrLines.first() shouldContain "noSuchUnit"
            okJson.getValue("units").jsonArray.forEach { r.stderr shouldContain it.jsonObject.str("name") }
        }

        // Processor の classpath のファイルが無い: 2
        val missingJar = dir.resolve("missing.jar")
        val (noJar, _) =
            model.rewritten(dir.resolve("no-jar")) {
                it.withUnitEdited("main") { u ->
                    JsonObject(
                        u +
                            (
                                "processors" to
                                    JsonArray(
                                        listOf(
                                            JsonObject(
                                                mapOf(
                                                    "component" to JsonPrimitive("example:missing:1.0"),
                                                    "classpath" to JsonArray(listOf(JsonPrimitive(missingJar.absolutePath))),
                                                ),
                                            ),
                                        ),
                                    )
                            ),
                    )
                }
            }
        runCli("generate", "--model", noJar.absolutePath).let { r ->
            r.exitCode shouldBe 2
            r.stderr shouldContain "missing.jar"
        }
    }

    case("CLI-03", "終了コードと診断の出力形式が仕様どおり（成功は 0、集計 1 行と JSON）") {
        val model = jvmMainModel()
        val (ok, _) = model.rewritten(tempDir("acg-cli-03"))

        // text: 標準出力の最後に集計 1 行。成功した単位数 = 全単位数、error 0
        runCli("generate", "--model", ok.absolutePath, "--unit", "main").let { r ->
            withClue(r.stderr) { r.exitCode shouldBe 0 }
            val summary = r.stdout.lines().last { it.isNotBlank() }
            summary shouldMatch SUMMARY
            val (succeeded, total, files, errors) = SUMMARY.matchEntire(summary)!!.destructured
            succeeded shouldBe total
            total shouldBe "1"
            (files.toInt() > 0) shouldBe true
            errors shouldBe "0"
        }

        // json: 標準出力に JSON 1 つ、標準エラーは空
        runCli("generate", "--model", ok.absolutePath, "--unit", "main", "--format", "json").let { r ->
            r.exitCode shouldBe 0
            withClue(r.stderr) { r.stderr.isBlank() shouldBe true }
            val root = Json.parseToJsonElement(r.stdout).jsonObject
            root.getValue("success").jsonPrimitive.boolean shouldBe true
            val unit =
                root
                    .getValue("units")
                    .jsonArray
                    .single()
                    .jsonObject
            unit.str("name") shouldBe "main"
            unit.getValue("success").jsonPrimitive.boolean shouldBe true
            unit.getValue("generatedFiles").jsonArray.shouldNotBeEmpty()
            unit.keys shouldContainAll listOf("rounds", "diagnostics")
        }
    }

    case("CLI-03", "終了コードと診断の出力形式が仕様どおり（生成の失敗は 1、1 行 1 診断）") {
        // TP-Bad の log-error（@BadTarget の宣言を指して logger.error）で、ファイルと行の付いた error を 1 つ出す
        val model = jvmMainModel()
        val sourceRoot =
            model.root
                .getValue("sourceSets")
                .jsonArray
                .map { it.jsonObject }
                .single { it.str("name") == "main" }
                .getValue("kotlinSourceRoots")
                .jsonArray
                .first()
                .jsonPrimitive.content
                .let { File(it).let { f -> if (f.isAbsolute) f else model.rootDir.resolve(it) } }
        sourceRoot.resolve("me/tbsten/analysis/code/gen/tp/bad/Broken.kt").apply {
            parentFile.mkdirs()
            writeText(
                "package me.tbsten.analysis.code.gen.tp.bad\n\n" +
                    "import me.tbsten.analysis.code.gen.tp.BadTarget\n\n@BadTarget\nclass Broken\n",
            )
        }
        val (bad, _) =
            model.rewritten(tempDir("acg-cli-03")) {
                it.withUnitEdited("main") { u ->
                    JsonObject(
                        u +
                            (
                                "options" to
                                    JsonObject(
                                        u.getValue("options").jsonObject +
                                            mapOf("tp.processors" to JsonPrimitive("Bad"), "tp.bad.modes" to JsonPrimitive("log-error")),
                                    )
                            ),
                    )
                }
            }

        runCli("generate", "--model", bad.absolutePath, "--unit", "main").let { r ->
            r.exitCode shouldBe 1
            // `<severity>: [<unit>][<processor>] <file>:<line>: <message>`
            val line = r.stderrLines.single { it.startsWith("error: ") }
            line shouldMatch Regex("""^error: \[main]\[[^\]]+] .*Broken\.kt:\d+: .+$""")
            val summary = r.stdout.lines().last { it.isNotBlank() }
            SUMMARY.matchEntire(summary)!!.destructured.let { (succeeded, total, _, errors) ->
                succeeded shouldBe "0"
                total shouldBe "1"
                errors shouldBe "1"
            }
        }

        runCli("generate", "--model", bad.absolutePath, "--unit", "main", "--format", "json").let { r ->
            r.exitCode shouldBe 1
            val root = Json.parseToJsonElement(r.stdout).jsonObject
            root.getValue("success").jsonPrimitive.boolean shouldBe false
            val diagnostic =
                root
                    .getValue("units")
                    .jsonArray
                    .single()
                    .jsonObject
                    .getValue("diagnostics")
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it.str("severity") == "error" }
            diagnostic.str("file") shouldMatch Regex(""".*Broken\.kt$""")
            (
                diagnostic
                    .getValue("line")
                    .jsonPrimitive.content
                    .toInt() > 0
            ) shouldBe true
            diagnostic.str("processor").isNotBlank() shouldBe true
        }
    }
})

/** `analysisCodeGen[<unit>]: plan=…` の観察ログ（ADR-039）。JSON の診断から単位ごとに取り出す。 */
private fun JsonObject.planOf(unit: String): String =
    getValue("units")
        .jsonArray
        .map { it.jsonObject }
        .single { it.str("name") == unit }
        .getValue("diagnostics")
        .jsonArray
        .map { it.jsonObject.str("message") }
        .single { it.contains("plan=") }

private fun JsonObject.unit(name: String): JsonObject = getValue("units").jsonArray.map { it.jsonObject }.single { it.str("name") == name }

private fun JsonObject.generatedFiles(name: String): List<String> =
    unit(name).getValue("generatedFiles").jsonArray.map {
        it.jsonPrimitive.content
    }

/** モデルの [sourceSet] の Kotlin ソースルート（ディスク上の絶対パス）。 */
private fun GradleModel.kotlinRoot(sourceSet: String): File =
    root
        .getValue("sourceSets")
        .jsonArray
        .map { it.jsonObject }
        .single { it.str("name") == sourceSet }
        .getValue("kotlinSourceRoots")
        .jsonArray
        .first()
        .jsonPrimitive.content
        .let { File(it).let { f -> if (f.isAbsolute) f else rootDir.resolve(it) } }

/** [unit] の Processor を TP-Bad の log-error だけにして、@BadTarget のあるソースを足す（生成の失敗を起こす）。 */
private fun JsonObject.failingUnit(unit: String): JsonObject =
    withUnitEdited(unit) { u ->
        JsonObject(
            u +
                (
                    "options" to
                        JsonObject(
                            u.getValue("options").jsonObject +
                                mapOf("tp.processors" to JsonPrimitive("Bad"), "tp.bad.modes" to JsonPrimitive("log-error")),
                        )
                ),
        )
    }

class CliE2ETest : E2ESpec({
    case("CLI-05", "複数の実行単位のうち 1 つが失敗しても、ほかの単位は最後まで生成し、終了コードは 1・集計は成功した単位だけを数える") {
        // 候補 CB-9（ADR-169）。commonMain は成功し、jvmMain は TP-Bad の error で失敗する
        val project = fixtureProject(Fixture.KMP)
        val model = mergedModel(project.buildAndCaptureModels("compileKotlinJvm"))
        model.kotlinRoot("jvmMain").resolve("fixture/kmp/Broken.kt").apply {
            parentFile.mkdirs()
            writeText("package fixture.kmp\n\nimport me.tbsten.analysis.code.gen.tp.BadTarget\n\n@BadTarget\nclass Broken\n")
        }
        val dir = tempDir("acg-cli-05")
        val (modelFile, edited) = model.rewritten(dir) { it.failingUnit("jvmMain") }
        val args = arrayOf("generate", "--model", modelFile.absolutePath, "--unit", "commonMain", "--unit", "jvmMain")

        runCli(*args).let { r ->
            r.exitCode shouldBe 1
            // 集計は「成功した単位数/全単位数」: commonMain だけ成功
            SUMMARY.matchEntire(r.stdout.lines().last { it.isNotBlank() })!!.destructured.let { (succeeded, total, _, errors) ->
                succeeded shouldBe "1"
                total shouldBe "2"
                errors shouldBe "1"
            }
            // 失敗した単位の診断は、その単位の名前つきで出る
            r.stderrLines.single { it.startsWith("error: ") } shouldContain "[jvmMain]"
        }

        runCli(*args, "--format", "json").let { r ->
            r.exitCode shouldBe 1
            val root = Json.parseToJsonElement(r.stdout).jsonObject
            root.getValue("success").jsonPrimitive.boolean shouldBe false
            root
                .unit("commonMain")
                .getValue("success")
                .jsonPrimitive.boolean shouldBe true
            root
                .unit("jvmMain")
                .getValue("success")
                .jsonPrimitive.boolean shouldBe false
            root.generatedFiles("commonMain").shouldNotBeEmpty()
            // 失敗した単位は生成物を残さない（ADR-014）
            root.generatedFiles("jvmMain") shouldBe emptyList()
        }

        // 成功した単位の生成物はディスクにも出ている。失敗した単位の出力ディレクトリは空
        fun outputs(unit: String) =
            outputsOf(
                edited
                    .getValue(
                        "units",
                    ).jsonArray
                    .map { it.jsonObject }
                    .single { it.str("name") == unit }
                    .getValue("outputDirs")
                    .jsonObject,
                model.rootDir,
            )
        outputs("commonMain").shouldNotBeEmpty()
        outputs("jvmMain") shouldBe emptyMap()
    }

    case("CLI-06", "同じモデルで続けて流すと 2 回目からは増分になり、ソースの追加が反映され（前回の出力は引き継ぐ）、--force-full で全件に戻せる") {
        // 候補 CB-9（ADR-169）。増分の判断は --format json の診断（analysisCodeGen[<unit>]: plan=…、ADR-039）で見る
        val model = jvmMainModel()
        val (modelFile, edited) = model.rewritten(tempDir("acg-cli-06"))
        val args = arrayOf("generate", "--model", modelFile.absolutePath, "--unit", "main", "--format", "json")

        fun run(vararg extra: String): JsonObject =
            runCli(*args, *extra).let { r ->
                withClue("stdout:\n${r.stdout}\nstderr:\n${r.stderr}") { r.exitCode shouldBe 0 }
                Json.parseToJsonElement(r.stdout).jsonObject
            }

        fun diskOutputs() =
            outputsOf(
                edited
                    .getValue(
                        "units",
                    ).jsonArray
                    .map { it.jsonObject }
                    .single { it.str("name") == "main" }
                    .getValue("outputDirs")
                    .jsonObject,
                model.rootDir,
            )

        // 1 回目は全件
        val first = run()
        first.planOf("main") shouldContain "plan=full"
        val firstOutputs = diskOutputs()
        firstOutputs.shouldNotBeEmpty()

        // 何も変えない 2 回目は増分で、処理するソースは 0。出力は変わらない
        val second = run()
        second.planOf("main").let {
            it shouldContain "plan=incremental"
            it shouldContain "dirty=0"
        }
        diskOutputs() shouldBe firstOutputs

        // ソースを 1 つ足すと、そのソースだけが dirty で、増えた生成物が出る。残りは前回のものを引き継ぐ
        model.kotlinRoot("main").resolve("fixture/jvm/Extra.kt").apply {
            parentFile.mkdirs()
            writeText("package fixture.jvm\n\nimport me.tbsten.analysis.code.gen.tp.Mapped\n\n@Mapped\nclass Extra(val id: Int)\n")
        }
        val third = run()
        third.planOf("main").let {
            // 増えたファイルに加えて、それを集める出力（Registry など）に関係する分も dirty になる。全件ではなく、前回の出力も引き継ぐ
            it shouldContain "plan=incremental"
            Regex("""dirty=(\d+)""").find(it)!!.groupValues[1].toInt() shouldBeGreaterThan 0
            Regex("""retainedOutputs=(\d+)""").find(it)!!.groupValues[1].toInt() shouldBeGreaterThan 0
        }
        val thirdOutputs = diskOutputs()
        (thirdOutputs.keys - firstOutputs.keys).any { it.endsWith("ExtraMapper.kt") } shouldBe true
        firstOutputs.forEach { (path, content) -> thirdOutputs[path] shouldBe content }

        // --force-full は前回の状態を使わず全件。結果は同じ
        val forced = run("--force-full")
        // --force-full の実行は増分の計画を立てない（観察ログの plan=incremental が出ない）
        forced
            .unit(
                "main",
            ).getValue("diagnostics")
            .jsonArray
            .map { it.jsonObject.str("message") }
            .none { it.contains("plan=incremental") } shouldBe
            true
        diskOutputs() shouldBe thirdOutputs
    }
})
