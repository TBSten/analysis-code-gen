package me.tbsten.analysis.code.gen.e2e.support

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import java.io.File
import java.net.URI
import java.nio.file.Files

// ACG-46 の補助（保留テスト③: RW・TST・VER・DOC・PERF・MEM）。ADR-037
// 実用 Processor のサンプル（fixtures/real-world）と、上流のテストスイートの実行をまとめる。

/** リポジトリのルート。テストの作業ディレクトリ（モジュール直下）から上にたどって探す。 */
internal val repoRoot: File by lazy {
    generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .firstOrNull { it.resolve("gradle/kotlin-versions.txt").isFile && it.resolve("quality").isDirectory }
        ?: error("リポジトリのルートが見つからない（user.dir=${System.getProperty("user.dir")}）")
}

/** サンプルを動かす実行系。`-Pacg.fixture.engine` の値（ADR-027・037）。 */
internal enum class SampleEngine(val property: String) {
    /** 公式 KSP2 + 元の Processor（比較の基準 K）。 */
    Ksp2("ksp"),

    /** analysisCodeGen の Bridge + 元の Processor（B）。 */
    Bridge("bridge"),

    /** analysisCodeGen + Native 書き直し版（N）。 */
    Native("native"),
}

/** `fixtures/processors/processors.toml`（ADR-019）の 1 件。版は直書きせずここから読む。 */
internal data class TargetProcessor(
    val id: String,
    val name: String,
    val version: String,
    val artifacts: List<String>,
    /** `github:<owner>/<repo>@<SHA>` か `maven-sources:...`。 */
    val source: String,
)

internal object TargetProcessors {
    val all: List<TargetProcessor> by lazy { parse(repoRoot.resolve("fixtures/processors/processors.toml").readText()) }

    fun of(id: String): TargetProcessor = all.firstOrNull { it.id == id } ?: error("processors.toml に $id が無い")

    // 標準ライブラリだけで読む。processors.toml は `key = "value"` と `key = ["a", "b"]` しか使わない（processors.py が検査）
    internal fun parse(toml: String): List<TargetProcessor> =
        toml.split("[[processor]]").drop(1).map { block ->
            val values =
                block
                    .lines()
                    .map { it.substringBefore(" #").trim() }
                    .filter { "=" in it && !it.startsWith("#") }
                    .associate { it.substringBefore("=").trim() to it.substringAfter("=").trim() }

            fun str(key: String) = values[key]?.removeSurrounding("\"") ?: error("processors.toml の $key が無い: $block")
            TargetProcessor(
                id = str("id"),
                name = str("name"),
                version = str("version"),
                artifacts = Regex("\"([^\"]+)\"").findAll(values["artifacts"].orEmpty()).map { it.groupValues[1] }.toList(),
                source = str("source"),
            )
        }
}

/**
 * 実用 Processor のサンプルプロジェクト（`fixtures/real-world/<processor>/<sample>`、ADR-037）。
 *
 * 各サンプルは独立した Gradle ビルドで、F-* と同じく `-Pacg.fixture.engine` で K / B / N を切り替える。
 * 生成コードを使う実行時テスト（`src/test`）を持ち、どの実行系でも同じテストが通ることを確かめる。
 */
internal class RealWorldSample private constructor(
    val processorId: String,
    val name: String,
    val projectDir: File,
) {
    /** サンプルのビルドを流す。成功を期待する。 */
    fun build(
        engine: SampleEngine,
        vararg tasks: String,
    ): BuildResult = retryOnTransientNetworkFailure { runner(engine, *tasks).build() }

    fun buildAndFail(
        engine: SampleEngine,
        vararg tasks: String,
    ): BuildResult = runner(engine, *tasks).buildAndFail()

    fun runner(
        engine: SampleEngine,
        vararg tasks: String,
    ): GradleRunner =
        GradleRunner
            .create()
            .withProjectDir(projectDir)
            .withArguments(tasks.toList() + gradleArgs(engine))
            .forwardOutput()

    /** [module] の [sourceSet] で生成されたファイル（ルートからの相対パス → 中身、改行は LF）。 */
    fun generated(
        engine: SampleEngine,
        sourceSet: String = "main",
        module: String = "",
    ): Map<String, String> = generatedFiles(projectDir.resolve(module), engine, sourceSet)

    /** `build/test-results` の JUnit XML を集計する。 */
    fun testReport(module: String = ""): TestReport = TestReport.read(projectDir.resolve(module).resolve("build/test-results"))

    companion object {
        /** `fixtures/real-world/<processor>/<sample>` を一時ディレクトリに写して開く。 */
        fun open(
            processorId: String,
            name: String,
        ): RealWorldSample {
            val source = repoRoot.resolve("fixtures/real-world/${processorId.lowercase()}/$name")
            check(source.isDirectory) { "サンプル ${source.relativeTo(repoRoot)} がまだ無い（ADR-037 の置き場に作る）" }
            val dir = Files.createTempDirectory("acg-rw-${processorId.lowercase()}-$name").toFile()
            copyProject(source, dir)
            return RealWorldSample(processorId, name, dir)
        }
    }
}

/**
 * 別々の一時ディレクトリのサンプルを何十個も同じ Gradle daemon で流すと、daemon のメモリが増え続ける
 * （RW-ALL-I1 の 20 履歴 × 9 サンプルで 1 つの daemon が 11GB まで膨らみ、OOM で落ちた。ADR-092）。
 * 履歴を当てるテストが対象ごとに [recycle] を呼び、daemon を新しくして増えた分を捨てる。
 *
 * TestKit は `--stop` を受けないので、BenchSupport の `stopDaemons` と同じく JVM の `-XX` オプションに印を付けて別の daemon にし、
 * 前の印の daemon（と、同じ引数を受け継ぐ Kotlin daemon）を自分で止める。
 */
internal object RwDaemons {
    private const val MARKER = "-XX:ErrorFile=/tmp/acg-rw-daemon-"

    @Volatile private var current: String? = null

    private val killOnExit: Unit by lazy { Runtime.getRuntime().addShutdownHook(Thread { killMarked() }) }

    /** [gradleArgs] に足す、現在の印付きの daemon の引数。[recycle] をまだ呼んでいなければ無い。 */
    fun jvmArgs(): List<String> = current?.let { listOf("-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8 $MARKER$it.log") }.orEmpty()

    /** 前の daemon を止め、次のビルドからは新しい daemon で動かす（依存のキャッシュは Gradle ユーザーホームに残る）。 */
    fun recycle() {
        killMarked()
        current =
            java.util.UUID
                .randomUUID()
                .toString()
        killOnExit
    }

    /** 使い終わった印の daemon を止め、ほかのテストが印付きの引数を受け継がないようにする。 */
    fun release() {
        killMarked()
        current = null
    }

    private fun killMarked() {
        ProcessHandle
            .allProcesses()
            .filter { p ->
                p
                    .info()
                    .commandLine()
                    .map { it.contains(MARKER) }
                    .orElse(false)
            }.forEach { it.destroyForcibly() }
    }
}

/** ビルドに共通で渡す引数。Processor の版は processors.toml から渡す（ADR-019）。 */
internal fun gradleArgs(engine: SampleEngine): List<String> =
    buildList {
        addAll(RwDaemons.jvmArgs())
        add("-Pacg.fixture.engine=${engine.property}")
        // サンプルは一時ディレクトリに写して動かすので、build-support がリポジトリのルートを探せない
        add("-Pacg.repoRoot=${repoRoot.absolutePath}")
        add("-Pacg.fixture.repo=${repoRoot.resolve("build/fixture-repo").absolutePath}")
        System.getProperty("acg.kotlin")?.takeIf { it.isNotBlank() }?.let { add("-Pacg.kotlin=$it") }
        System.getProperty("acg.mavenMirror")?.takeIf { it.isNotBlank() }?.let { add("-Pacg.mavenMirror=$it") }
        TargetProcessors.all.forEach { add("-Pacg.processor.${it.id}.version=${it.version}") }
        add("--stacktrace")
    }

/** 生成物の置き場。K は KSP2 の、B / N は ADR-016 の SourceSet 単位（無ければ Compilation 単位）の出力ディレクトリ。 */
internal fun generatedRoot(
    projectDir: File,
    engine: SampleEngine,
    sourceSet: String,
): File =
    when (engine) {
        SampleEngine.Ksp2 ->
            projectDir.resolve("build/generated/ksp").let { base ->
                // KMP は `ksp/<ターゲット>/<ターゲット>Main`（例: `ksp/jvm/jvmMain`）に出る。JVM 単体は `ksp/main`
                base.resolve(sourceSet).takeIf { it.isDirectory } ?: base.resolve("${sourceSet.removeSuffix("Main")}/$sourceSet")
            }
        SampleEngine.Bridge, SampleEngine.Native ->
            projectDir.resolve("build/generated/analysisCodeGen").let { base ->
                // Android の Variant（debug など）は Compilation 単位の実行なので `compilations/<名前>` に出る（ADR-016・080）
                base.resolve(sourceSet).takeIf { it.isDirectory } ?: base.resolve("compilations/$sourceSet")
            }
    }

/** 生成物を「`kotlin/…`・`java/…`・`resources/…` の相対パス → 中身」で読む。差分テストでそのまま比べられる形（辞書順・LF）。 */
internal fun generatedFiles(
    projectDir: File,
    engine: SampleEngine,
    sourceSet: String,
): Map<String, String> {
    val root = generatedRoot(projectDir, engine, sourceSet)
    if (!root.isDirectory) return emptyMap()
    return root
        .walkTopDown()
        .filter { it.isFile }
        // KSP2 は classes/ にもコピーを置く。比べるのはソースとリソースだけ
        .filter { f -> listOf("kotlin", "java", "resources").any { f.relativeTo(root).path.startsWith(it) } }
        .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText().replace("\r\n", "\n") }
        .toSortedMap()
}

/** JUnit XML の集計。実行時テストが「通った」と言えるのは、1 件以上走って失敗もエラーも無いとき。 */
internal data class TestReport(val tests: Int, val failures: Int, val errors: Int, val skipped: Int) {
    val passedSomething: Boolean get() = tests > 0 && failures == 0 && errors == 0

    companion object {
        private val SUITE = Regex("""<testsuite\b[^>]*>""")

        private fun attr(
            tag: String,
            name: String,
        ) = Regex("""\b$name="(\d+)"""")
            .find(tag)
            ?.groupValues
            ?.get(1)
            ?.toInt() ?: 0

        fun read(dir: File): TestReport {
            val tags =
                dir
                    .walkTopDown()
                    .filter { it.isFile && it.name.startsWith("TEST-") && it.extension == "xml" }
                    .flatMap { SUITE.findAll(it.readText()).map { m -> m.value } }
                    .toList()
            return TestReport(
                tests = tags.sumOf { attr(it, "tests") },
                failures = tags.sumOf { attr(it, "failures") },
                errors = tags.sumOf { attr(it, "errors") },
                skipped = tags.sumOf { attr(it, "skipped") },
            )
        }
    }
}

/**
 * 上流 Processor 自身のテストスイート（RW-*-B3、ADR-037・ADR-100）。processors.toml の固定コミットを取得し、同じ Gradle ビルドを
 * KSP2（上流のまま）と Bridge（`fixtures/real-world/upstream/<id>.patch` で KSP の部分だけ Bridge に直したもの）で流す。
 *
 * - Gradle は上流のラッパーが指す版で動かす（上流の Kotlin・plugin はその版を前提にしているため）
 * - patch は plugin の差し替え・Processor の付け替え・KSP の Gradle 設定の移し替えだけ。テストのコードには触れない
 * - 上流が使う古い Kotlin と KSP の版は、リポジトリの catalog の版（対応する版）に書き換える。Bridge は対応外の Kotlin では動かないため
 * - 初期化スクリプト `fixtures/real-world/init/ksp-to-bridge.init.gradle.kts` が取得元（fixture-repo・Analysis API・ミラー）を足す
 */
internal object UpstreamSuite {
    /** Kotlin 2.5 の KGP が要る Gradle の最低版。 */
    private const val KOTLIN_25_MIN_GRADLE = "8.14.3"

    /** 上流のうち Gradle のプロジェクトが置かれているサブディレクトリ（既定はリポジトリのルート）。 */
    private val projectSubdir = mapOf("KOI" to "examples")

    /** 上流を `build/acg/upstream/<id>` に取得する（取得済みなら再利用）。返すのは Gradle のプロジェクトのディレクトリ。 */
    fun checkout(id: String): File {
        val processor = TargetProcessors.of(id)
        val match = Regex("""github:([^@]+)@([0-9a-f]{40})""").matchEntire(processor.source)
        checkNotNull(match) { "$id の上流は GitHub の固定コミットではない: ${processor.source}" }
        val (repo, sha) = match.destructured
        val root = repoRoot.resolve("build/acg/upstream/${id.lowercase()}")
        if (!root.resolve(".git").isDirectory) {
            root.mkdirs()
            git(root, "init", "-q")
            git(root, "remote", "add", "origin", "https://github.com/$repo.git")
        }
        git(root, "fetch", "-q", "--depth", "1", "origin", sha)
        git(root, "checkout", "-q", "--force", sha)
        return projectSubdir[id]?.let(root::resolve) ?: root
    }

    /** 上流の [tasks] を [engine] で流す。Bridge なら KSP の部分を Bridge に直してから流す。 */
    fun run(
        dir: File,
        engine: SampleEngine,
        vararg tasks: String,
    ): BuildResult {
        val root = generateSequence(dir) { it.parentFile }.first { it.resolve(".git").isDirectory }
        val id = root.name.uppercase()
        harnessOf(id)?.let {
            // 土台で流す上流は、KSP2 でも通らないテストを K と B の両方で外す patch を当てる（ADR-100）
            // K と B を同じ checkout で順に流すので、前の実行で当てた patch は戻してから当てる
            git(root, "checkout", "-q", "--force", "--", ".")
            applyPatch(root, id)
            return runHarness(root, it, engine, tasks.toList())
        }
        // 前の実行の書き換えを捨て、上流のままにしてから必要なものを当てる（K と B を同じ checkout で順に流すため）
        git(root, "checkout", "-q", "--force", "--", ".")
        if (engine != SampleEngine.Ksp2) prepareBridge(root, id)
        val init = repoRoot.resolve("fixtures/real-world/init/ksp-to-bridge.init.gradle.kts")
        check(init.isFile) { "初期化スクリプト ${init.relativeTo(repoRoot)} がまだ無い（ADR-037）" }
        val args =
            buildList {
                addAll(tasks)
                add("--continue")
                addAll(listOf("--init-script", init.absolutePath))
                addAll(gradleArgs(engine))
                // GitHub Actions の setup-java が JDK 17 を JAVA_HOME_17_X64 で渡す。上流の jvmToolchain(17) が見つけられるようにする
                System.getenv("JAVA_HOME_17_X64")?.let { add("-Porg.gradle.java.installations.paths=$it") }
            }
        val runner =
            GradleRunner
                .create()
                .withProjectDir(dir)
                .withArguments(args)
                .forwardOutput()
        wrapperDistribution(dir)?.let { runner.withGradleDistribution(if (engine == SampleEngine.Ksp2) it else bridgeDistribution(it)) }
        return retryOnTransientNetworkFailure { runner.build() }
    }

    /**
     * 上流のビルドを現在の Gradle・Kotlin で動かせないとき（Moshi 1.15.2 は Gradle 7・Kotlin 1.8）の土台。
     * 上流のテストのソースだけを取り込む独立したビルドが `fixtures/real-world/<id>/upstream` にあり、K / B は `-Pacg.fixture.engine` で切り替える（ADR-100）。
     */
    private fun harnessOf(id: String): File? = repoRoot.resolve("fixtures/real-world/${id.lowercase()}/upstream").takeIf { it.isDirectory }

    private fun runHarness(
        root: File,
        harness: File,
        engine: SampleEngine,
        tasks: List<String>,
    ): BuildResult {
        // 結果（build/test-results）は checkout の下に置き、TestReport が checkout を見れば足りるようにする。前の実行の結果は残さない
        val work = root.resolve("acg-harness")
        work.deleteRecursively()
        copyProject(harness, work)
        val args = tasks + "--continue" + gradleArgs(engine) + "-Pacg.upstream.dir=${root.absolutePath}"
        return retryOnTransientNetworkFailure {
            GradleRunner
                .create()
                .withProjectDir(work)
                .withArguments(args)
                .forwardOutput()
                .build()
        }
    }

    /** 上流のラッパー（`gradle/wrapper/gradle-wrapper.properties`）が指す Gradle の配布 URL。 */
    private fun wrapperDistribution(dir: File): URI? {
        val props =
            generateSequence(dir) { it.parentFile }
                .map { it.resolve("gradle/wrapper/gradle-wrapper.properties") }
                .firstOrNull { it.isFile } ?: return null
        val url = props.readLines().firstOrNull { it.startsWith("distributionUrl=") } ?: return null
        return URI(url.substringAfter('=').replace("\\:", ":"))
    }

    /**
     * Bridge の実行に使う Gradle の配布 URL。Kotlin 2.5 の KGP は Gradle 8.14 以上を要るので、上流のラッパー（cream.kt は 8.13）が
     * それより古いときは [KOTLIN_25_MIN_GRADLE] に上げる。K（KSP2）は上流の Kotlin のままなので上流のラッパーのまま（ADR-139）。
     */
    private fun bridgeDistribution(wrapper: URI): URI {
        if (!kotlinAtLeast(kotlinUnderTest(), 2, 5)) return wrapper
        val version = Regex("""gradle-([0-9][0-9.]*)""").find(wrapper.toString())?.groupValues?.get(1) ?: return wrapper
        if (compareVersions(version, KOTLIN_25_MIN_GRADLE) >= 0) return wrapper
        return URI(wrapper.toString().replace("gradle-$version", "gradle-$KOTLIN_25_MIN_GRADLE"))
    }

    /** 動かす Kotlin（-Pacg.kotlin、無ければ catalog の kotlin）。 */
    private fun kotlinUnderTest(): String {
        System.getProperty("acg.kotlin")?.takeIf { it.isNotBlank() }?.let { return it }
        val catalog = repoRoot.resolve("gradle/libs.versions.toml").readText()
        return Regex("""(?m)^kotlin\s*=\s*"([^"]*)"""").find(catalog)?.groupValues?.get(1)
            ?: error("gradle/libs.versions.toml に kotlin が無い")
    }

    private fun kotlinAtLeast(
        version: String,
        major: Int,
        minor: Int,
    ): Boolean {
        val parts = version.split('.', '-').mapNotNull { it.toIntOrNull() }
        val m = parts.getOrElse(0) { 0 }
        val n = parts.getOrElse(1) { 0 }
        return m > major || (m == major && n >= minor)
    }

    private fun compareVersions(
        a: String,
        b: String,
    ): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /**
     * Kotlin 2.5 以降の KGP が上流のビルドに出すエラーを避ける書き換え。上流のテストのコードには触れない（ADR-139）。
     * - KIN: build-logic が `macosX64()` などを呼ぶ。Kotlin 2.5 で Native の一部（macosX64・tvosX64・watchosArm32・watchosX64）は
     *   コンパイルが非対応になり、呼び出しがエラーになる。JVM のテストを流すだけなので、その呼び出しを外す
     */
    private fun adaptForKotlin25(
        root: File,
        id: String,
    ) {
        if (!kotlinAtLeast(kotlinUnderTest(), 2, 5)) return
        if (id == "KIN") {
            val removed = Regex("""(?m)^[ \t]*(macosX64|tvosX64|watchosArm32|watchosX64)\(\)[ \t]*(\{[^\n]*\})?[ \t]*\n""")
            root
                .walkTopDown()
                .onEnter { it.name != ".git" && it.name != "build" }
                .filter { it.isFile && it.name.endsWith(".gradle.kts") }
                .forEach { f -> f.readText().let { text -> if (removed.containsMatchIn(text)) f.writeText(removed.replace(text, "")) } }
        }
    }

    private fun applyPatch(
        root: File,
        id: String,
    ) {
        val patch = repoRoot.resolve("fixtures/real-world/upstream/${id.lowercase()}.patch")
        check(patch.isFile) { "$id の patch ${patch.relativeTo(repoRoot)} が無い（ADR-100）" }
        git(root, "apply", "--whitespace=nowarn", patch.absolutePath)
    }

    /** Bridge で流すための書き換え: patch を当て、各 `libs.versions.toml` の Kotlin と KSP の版を対応する版にする。 */
    private fun prepareBridge(
        root: File,
        id: String,
    ) {
        applyPatch(root, id)
        adaptForKotlin25(root, id)
        val catalog = repoRoot.resolve("gradle/libs.versions.toml").readText()

        fun version(key: String) =
            Regex("""(?m)^$key\s*=\s*"([^"]*)"""").find(catalog)?.groupValues?.get(1) ?: error("gradle/libs.versions.toml に $key が無い")
        val kotlin = System.getProperty("acg.kotlin")?.takeIf { it.isNotBlank() } ?: version("kotlin")
        val ksp = version("ksp")
        root
            .walkTopDown()
            .onEnter { it.name != ".git" && it.name != "build" && it.name != "node_modules" }
            .filter { it.isFile && it.name == "libs.versions.toml" }
            .forEach { file ->
                file.writeText(
                    file
                        .readText()
                        .replace(Regex("""(?m)^kotlin(\s*=\s*)"[^"]*""""), "kotlin$1\"$kotlin\"")
                        .replace(Regex("""(?m)^ksp(\s*=\s*)"[^"]*""""), "ksp$1\"$ksp\""),
                )
            }
    }

    private fun git(
        dir: File,
        vararg args: String,
    ) {
        val process = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")} が失敗: $out" }
    }
}

/**
 * プロジェクトを写す。settings の `includeBuild("相対パス")` は写し元からの絶対パスに直す
 * （F-* の build-support などを一時ディレクトリからも読めるように）。
 */
internal fun copyProject(
    source: File,
    target: File,
) {
    source.copyRecursively(target, overwrite = true)
    target
        .walkTopDown()
        .filter { it.isFile && it.name.startsWith("settings") && it.name.endsWith(".gradle.kts") }
        .forEach { file ->
            val origin = source.resolve(file.relativeTo(target).path).parentFile
            val text =
                Regex("""includeBuild\("([^"]+)"\)""").replace(file.readText()) { m ->
                    val path = m.groupValues[1]
                    if (File(
                            path,
                        ).isAbsolute
                    ) {
                        m.value
                    } else {
                        "includeBuild(\"${origin.resolve(path).canonicalFile.invariantSeparatorsPath}\")"
                    }
                }
            file.writeText(text)
        }
}

/**
 * コンパイル結果の公開 ABI（三者差分の段階 1、XD-05）。[classesDir] 以下の全 .class を `javap -public` で読み、
 * クラスごとの公開シグネチャを辞書順に並べる。ユーザーのコードは同じなので、差は生成物から来る。
 */
internal fun publicAbi(classesDir: File): Map<String, List<String>> {
    val javap = File(System.getProperty("java.home"), "bin/javap").takeIf { it.isFile }?.path ?: "javap"
    return classesDir
        .walkTopDown()
        .filter { it.isFile && it.extension == "class" }
        .sortedBy { it.relativeTo(classesDir).invariantSeparatorsPath }
        .associate { file ->
            val process = ProcessBuilder(javap, "-public", file.absolutePath).redirectErrorStream(true).start()
            val lines = process.inputStream.bufferedReader().readLines()
            check(process.waitFor() == 0) { "javap が失敗: $file\n${lines.joinToString("\n")}" }
            // 1 行目の "Compiled from ..." はソースファイル名なので比べない
            file.relativeTo(classesDir).invariantSeparatorsPath to
                lines.filterNot { it.startsWith("Compiled from") }.map { it.trim() }.sorted()
        }
}
