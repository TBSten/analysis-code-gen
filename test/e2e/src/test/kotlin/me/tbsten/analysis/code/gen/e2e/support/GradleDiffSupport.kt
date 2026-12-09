package me.tbsten.analysis.code.gen.e2e.support

import me.tbsten.analysis.code.gen.differential.DiagnosticRecord
import me.tbsten.analysis.code.gen.differential.DiffInput
import me.tbsten.analysis.code.gen.differential.DiffSource
import me.tbsten.analysis.code.gen.differential.EngineKind
import me.tbsten.analysis.code.gen.differential.EngineRun
import me.tbsten.analysis.code.gen.differential.EngineRunner
import me.tbsten.analysis.code.gen.differential.RunMetrics
import me.tbsten.analysis.code.gen.differential.RunOutput
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import org.gradle.testkit.runner.UnexpectedBuildFailure
import java.io.File

// 複数 SourceSet・Android の入力を、Gradle フィクスチャで K（KSP2）と B（Bridge）に実際にビルドさせて比べる口（CB-3、ADR-162）。
// 同じプロセス内の K・B は SourceSet を 1 つしか持てない（ADR-087）ので、expect/actual を commonMain・プラットフォームに置く入力や
// androidMain の入力は、ここで KMP のプロジェクトを作って流す。

/**
 * 入力を Gradle で流す SourceSet の割り当て。カタログの `FILE:` の `<module>/<SourceSet>/<パス>`（または `<SourceSet>/<パス>`）から作る。
 *
 * クラウドの Agent 環境と CI で同じにビルドできるよう、プラットフォームは jvm と js（と、Android SDK があれば android）にする。
 * Kotlin/Native のターゲット（iOS・linux など）は取れない環境があるので、`iosMain` `appleMain` `nativeMain` などは js の SourceSet に寄せる。
 * 「共通・中間・プラットフォームに分かれた SourceSet を Processor が渡り歩く」ことを見るのが目的で、ターゲットの種類は問わない。
 */
internal enum class GradleSourceSet(val dir: String) {
    COMMON("commonMain"),
    JVM("jvmMain"),
    JS("jsMain"),
    ANDROID("androidMain"),
    ;

    companion object {
        /** [name] を割り当てる。テストの SourceSet など扱えないものは null。 */
        fun of(name: String): GradleSourceSet? {
            val n = name.lowercase()
            return when {
                n.endsWith("test") -> null
                n == "main" || n == "commonmain" -> COMMON
                n.startsWith("android") -> ANDROID
                n.startsWith("jvm") -> JVM
                NATIVE_OR_WEB.any { n.startsWith(it) } -> JS
                else -> null
            }
        }

        private val NATIVE_OR_WEB =
            listOf("js", "web", "wasm", "ios", "apple", "native", "macos", "linux", "mingw", "watchos", "tvos", "desktop")
    }
}

/** カタログの `FILE:` の値を、モジュール・SourceSet・相対パスに分ける（catalog.py の `SrcFile` と同じ規則）。 */
internal data class SplitFile(
    val module: String,
    val sourceSet: String,
    val path: String,
) {
    companion object {
        fun of(file: String): SplitFile {
            val parts = file.split('/')

            fun isSet(s: String) = s.endsWith("Main") || s.endsWith("Test") || s == "main" || s == "test"
            return when {
                parts.size >= 3 && isSet(parts[1]) -> SplitFile(parts[0], parts[1], parts.drop(2).joinToString("/"))
                parts.size >= 2 && isSet(parts[0]) -> SplitFile("", parts[0], parts.drop(1).joinToString("/"))
                else -> SplitFile("", DiffSource.MAIN, file)
            }
        }
    }
}

/** この環境で Android のビルドができるか（Android SDK の場所がある）。CI の ubuntu ランナーにはあり、クラウドの Agent 環境には無い。 */
internal val androidSdkAvailable: Boolean by lazy {
    listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").any { key -> System.getenv(key)?.let { File(it).isDirectory } == true } ||
        File(E2EEnvironment.repoRoot, "local.properties").let { f -> f.isFile && f.readText().contains("sdk.dir") }
}

/**
 * 同じプロセス内の K・B では流せず、Gradle で流す入力か。SourceSet が 2 つ以上（`dependsOn` が要る）か、Android の SourceSet を持つ。
 * Android は SDK が無い環境では流せないので、従来どおり同じプロセス内で動かす（SDK のある CI で深く確かめる）。
 */
internal fun DiffInput.needsGradle(): Boolean {
    val sets = sources.mapNotNull { it.gradleSourceSet() }.toSet()
    return sets.size > 1 || (GradleSourceSet.ANDROID in sets && androidSdkAvailable)
}

/** カタログの入力は SourceSet を `FILE:` のパスに持つ（[DiffSource.sourceSet] は main のまま）ので、パスからも読む。 */
private fun DiffSource.gradleSourceSet(): GradleSourceSet? =
    GradleSourceSet.of(if (sourceSet != DiffSource.MAIN) sourceSet else SplitFile.of(path).sourceSet)

/** Gradle の実行系。K は KSP2、B は analysisCodeGen の Bridge。 */
internal class GradleDiffRunner(
    override val engine: EngineKind,
) : EngineRunner {
    init {
        require(engine == EngineKind.K || engine == EngineKind.B) { "Gradle で流せる実行系は K と B だけ: $engine" }
    }

    override fun run(input: DiffInput): EngineRun {
        if (input.processors.any { it.ksp == null }) return EngineRun.Unavailable(engine, "KSP 版の無い Processor がある")
        val ids = input.processors.map { ProcessorId.valueOf(it.id) }
        val layout =
            GradleLayout.of(input, ids)
                ?: return EngineRun.Unavailable(engine, "Gradle で流せない SourceSet がある: ${input.sources.map { it.sourceSet }.distinct()}")
        val start = System.nanoTime()
        val kind = engine
        // ⭐️ KSP2 の Processor の実行順は、Gradle が `ksp` の configuration を解いた classpath の順で、書いた順にならない（koin と room は room が先になる）。
        // K の順は決められないので、K は何が先に動いたかをログから記録し、B は同じ順で動かす（Koin は「このラウンドで先に作られたファイル」で KoinMeta を出すか決める。ADR-172）
        val ordered = if (kind == EngineKind.B) GradleProcessorOrder.orderFor(ids) else ids
        val project =
            emptyProject {
                write("build.gradle.kts", layout.buildScript(kind, ordered, input.options))
                layout.files.forEach { (path, content) -> file(path).apply { parentFile.mkdirs() }.writeText(content) }
            }
        // K だけ `--info` で流す（「loaded provider(s)」が info で出る。診断は `e:`・`w:` の行だけを読むので `--info` の行は混ざらない）
        val result = project.runTasks(layout.tasks(kind) + if (kind == EngineKind.K) listOf("--info") else emptyList())
        if (kind == EngineKind.K) GradleProcessorOrder.record(ids, GradleProcessorOrder.parseKspProviderOrder(result.output))
        val output =
            RunOutput(
                success = result.tasks.none { it.outcome == TaskOutcome.FAILED },
                files = project.collectGenerated(kind),
                diagnostics = compilerDiagnostics(result.output),
                rounds = null,
                roots = listOf(project.dir.absolutePath, project.dir.canonicalPath).distinct(),
            )
        return EngineRun.Completed(engine, output, RunMetrics((System.nanoTime() - start) / 1_000_000))
    }

    /** 失敗するビルドも結果として受け取る。依存の取得の一時的な失敗だけはやり直す。 */
    private fun FixtureProject.runTasks(tasks: List<String>): BuildResult =
        try {
            retryOnTransientNetworkFailure { runner(*tasks.toTypedArray()).build() }
        } catch (e: UnexpectedBuildFailure) {
            e.buildResult
        }
}

/** Gradle のプロジェクト 1 つぶんの組み立て（ビルドスクリプトの材料・書くソース・流すタスク）。 */
internal class GradleLayout private constructor(
    val sourceSets: Set<GradleSourceSet>,
    /** プロジェクトの相対パス → 中身。 */
    val files: Map<String, String>,
    private val appliedTargets: Set<GradleSourceSet>,
) {
    /** 流すタスク。Compilation ごとに Processor を動かし、JVM と Android は生成コードを含めてコンパイルまで確かめる。 */
    fun tasks(engine: EngineKind): List<String> =
        buildList {
            add("compileKotlinJvm")
            if (GradleSourceSet.JS in appliedTargets) add(if (engine == EngineKind.K) "kspKotlinJs" else "analysisCodeGenJsMainCompilation")
            if (GradleSourceSet.ANDROID in sourceSets) add("compileAndroidMain")
        }

    fun buildScript(
        engine: EngineKind,
        ids: List<ProcessorId>,
        options: Map<String, String>,
    ): String {
        val android = GradleSourceSet.ANDROID in sourceSets
        val deps = ids.map { GRADLE_PROCESSORS.getValue(it) }
        val commonDeps = deps.flatMap { it.commonRuntime }.distinct()
        val jvmDeps = deps.flatMap { it.jvmRuntime }.distinct()
        val bridge = engine == EngineKind.B

        fun processorsOn(target: GradleSourceSet) = ids.filter { target in GRADLE_PROCESSORS.getValue(it).targets }
        return buildString {
            appendLine("plugins {")
            appendLine("    alias(libs.plugins.kotlin.multiplatform)")
            appendLine(if (bridge) "    id(\"me.tbsten.analysis.code.gen\")" else "    alias(libs.plugins.ksp)")
            if (android) appendLine("    alias(libs.plugins.android.kotlin.multiplatform.library)")
            appendLine("}")
            appendLine()
            appendLine("kotlin {")
            // expect / actual のクラスの Beta 警告を出さない（警告の文面が両方に出るだけで比べる意味がないため）
            appendLine("    compilerOptions { freeCompilerArgs.add(\"-Xexpect-actual-classes\") }")
            appendLine("    jvm()")
            appendLine("    js { nodejs() }")
            if (android) {
                appendLine("    androidLibrary {")
                appendLine("        namespace = \"acg.diff\"")
                appendLine("        compileSdk = 36")
                appendLine("        minSdk = 24")
                appendLine("    }")
            }
            appendLine("    sourceSets {")
            appendLine("        commonMain.dependencies {")
            commonDeps.forEach { appendLine("            implementation($it)") }
            appendLine("        }")
            appendLine("        jvmMain.dependencies {")
            jvmDeps.forEach { appendLine("            implementation($it)") }
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
            appendLine()
            if (bridge) {
                appendLine("analysisCodeGen {")
                options.forEach { (k, v) -> appendLine("    arg(\"$k\", \"$v\")") }
                appendLine("    compilations {")
                appliedTargets.forEach { t ->
                    appendLine(
                        // ⭐️ 文の区切りは `; `。空白だけだと `processor(a) processor(b)` が中置の呼び出しになり、2 つ目以降の Processor が登録されない（XD-06 の Gradle の組）
                        "        named(\"${t.dir}\") { ${processorsOn(
                            t,
                        ).joinToString("; ") { "processor(${GRADLE_PROCESSORS.getValue(it).dep})" }} }",
                    )
                }
                appendLine("    }")
                appendLine("}")
            } else {
                appendLine("dependencies {")
                appliedTargets.forEach { t ->
                    val configuration = "ksp" + t.dir.removeSuffix("Main").replaceFirstChar(Char::uppercase)
                    processorsOn(t).forEach { appendLine("    add(\"$configuration\", ${GRADLE_PROCESSORS.getValue(it).dep})") }
                }
                appendLine("}")
                if (options.isNotEmpty()) {
                    appendLine("ksp {")
                    options.forEach { (k, v) -> appendLine("    arg(\"$k\", \"$v\")") }
                    appendLine("}")
                }
            }
        }
    }

    companion object {
        /** [input] の SourceSet を割り当てて、書くファイルを決める。割り当てられない SourceSet があれば null。 */
        fun of(
            input: DiffInput,
            ids: List<ProcessorId>,
        ): GradleLayout? {
            // 印の無い（main の）ファイルは、組のすべてが KMP に置ける Processor なら commonMain、そうでなければ jvmMain
            val plain = if (ids.all { it.kmp }) GradleSourceSet.COMMON else GradleSourceSet.JVM
            val files = linkedMapOf<String, String>()
            val used = linkedSetOf<GradleSourceSet>()
            for (s in input.sources) {
                val split = SplitFile.of(s.path)
                val setName = if (s.sourceSet != DiffSource.MAIN) s.sourceSet else split.sourceSet
                val target = (if (setName == DiffSource.MAIN) plain else GradleSourceSet.of(setName)) ?: return null
                used += target
                val kind = if (split.path.endsWith(".java")) "java" else "kotlin"
                files.merge("src/${target.dir}/$kind/${split.path}", s.content) { a, _ -> a }
            }
            val applied = (used + GradleSourceSet.JVM).filter { it != GradleSourceSet.COMMON }.toSet()
            return GradleLayout(
                used.toSet(),
                files,
                applied
                    .filter { t ->
                        ids.any { t in GRADLE_PROCESSORS.getValue(it).targets }
                    }.toSet(),
            )
        }
    }
}

/** Processor ごとの、Gradle での使い方（依存の座標は `rw` の version catalog、ADR-037）。 */
private data class GradleProcessor(
    val dep: String,
    /** Processor を動かすターゲット（Compilation）。KMP の実行時ライブラリを持たないものは jvm と android だけ。 */
    val targets: Set<GradleSourceSet>,
    val commonRuntime: List<String> = emptyList(),
    val jvmRuntime: List<String> = emptyList(),
)

private val ALL_TARGETS = setOf(GradleSourceSet.JVM, GradleSourceSet.JS, GradleSourceSet.ANDROID)
private val JVM_ONLY = setOf(GradleSourceSet.JVM, GradleSourceSet.ANDROID)

private val GRADLE_PROCESSORS: Map<ProcessorId, GradleProcessor> =
    mapOf(
        ProcessorId.CRM to GradleProcessor("rw.cream.ksp", ALL_TARGETS, commonRuntime = listOf("rw.cream.runtime")),
        ProcessorId.MSH to GradleProcessor("rw.moshi.codegen", JVM_ONLY, jvmRuntime = listOf("rw.moshi.runtime")),
        ProcessorId.KOI to
            GradleProcessor(
                "rw.koin.compiler",
                ALL_TARGETS,
                commonRuntime = listOf("rw.koin.annotations", "rw.koin.core", "rw.koin.core.viewmodel"),
            ),
        ProcessorId.KIN to GradleProcessor("rw.kotlinInject.compiler", ALL_TARGETS, commonRuntime = listOf("rw.kotlinInject.runtimeKmp")),
        ProcessorId.DAG to GradleProcessor("rw.dagger.compiler", JVM_ONLY, jvmRuntime = listOf("rw.dagger.runtime")),
        // Room の KMP は js を持たない
        ProcessorId.ROM to GradleProcessor("rw.room.compiler", JVM_ONLY, commonRuntime = listOf("rw.room.runtime")),
    )

/**
 * 生成物を「`<kotlin|java|resources>/<Compilation>/<相対パス>`」で集める。K は `build/generated/ksp/<ターゲット>/<Compilation>/…`、
 * B は `build/generated/analysisCodeGen/compilations/<Compilation>/…`。Compilation 名（`jvmMain` など）は両方で同じ。
 */
private fun FixtureProject.collectGenerated(engine: EngineKind): Map<String, String> {
    val root =
        if (engine == EngineKind.K) dir.resolve("build/generated/ksp") else dir.resolve("build/generated/analysisCodeGen/compilations")
    if (!root.isDirectory) return emptyMap()
    return root
        .walkTopDown()
        .filter { it.isFile }
        .associate { f ->
            val parts = f.relativeTo(root).invariantSeparatorsPath.split('/')
            // K: <ターゲット>/<Compilation>/<種類>/<パス>、B: <Compilation>/<種類>/<パス>
            val rest = if (engine == EngineKind.K) parts.drop(1) else parts
            val (compilation, kind) = rest[0] to rest[1]
            "$kind/$compilation/${rest.drop(2).joinToString("/")}" to f.readText()
        }.toSortedMap()
}

private val COMPILER_LINE = Regex("""^([ew]): file://(\S+?):(\d+):\d+ (.*)$""")

/** Gradle の出力から、Kotlin コンパイラの診断（エラーと警告）を集める。位置は作業ディレクトリの外を相対にそろえる。 */
internal fun compilerDiagnostics(output: String): List<DiagnosticRecord> =
    output
        .lineSequence()
        .mapNotNull { line ->
            val m = COMPILER_LINE.matchEntire(line.trim()) ?: return@mapNotNull null
            val path = m.groupValues[2]
            val relative =
                when {
                    "/build/generated/" in path -> "generated/" + path.substringAfter("/kotlin/", path.substringAfterLast('/'))
                    "/src/" in path -> path.substringAfter("/src/")
                    else -> path.substringAfterLast('/')
                }
            DiagnosticRecord(
                severity = if (m.groupValues[1] == "e") DiagnosticRecord.Severity.Error else DiagnosticRecord.Severity.Warning,
                message = m.groupValues[4],
                location = "$relative:${m.groupValues[3]}",
            )
        }.toList()

/**
 * Gradle の K（KSP2）で実際に動いた Processor の順（ADR-172）。B は同じ順で動かして比べる。
 * 同じ ID の組を K が先に流した結果だけを覚える。K が流れていなければ、書いた順のまま。
 */
internal object GradleProcessorOrder {
    private val observed = java.util.concurrent.ConcurrentHashMap<Set<ProcessorId>, List<ProcessorId>>()

    fun record(
        ids: List<ProcessorId>,
        order: List<ProcessorId>,
    ) {
        if (order.size == ids.size && order.toSet() == ids.toSet()) observed[ids.toSet()] = order
    }

    fun orderFor(ids: List<ProcessorId>): List<ProcessorId> = observed[ids.toSet()] ?: ids

    private val PROVIDER_NAMES =
        listOf(
            "cream" to ProcessorId.CRM,
            "koin" to ProcessorId.KOI,
            "tatarka" to ProcessorId.KIN,
            "room" to ProcessorId.ROM,
            "moshi" to ProcessorId.MSH,
            "dagger" to ProcessorId.DAG,
        )

    /** `i: [ksp] loaded provider(s): [a.A, b.B]` の行から、Processor の ID を動いた順に返す。読めなければ空。 */
    fun parseKspProviderOrder(output: String): List<ProcessorId> {
        val line = output.lineSequence().firstOrNull { "loaded provider(s):" in it } ?: return emptyList()
        return line
            .substringAfter("loaded provider(s):")
            .trim()
            .removePrefix("[")
            .removeSuffix("]")
            .split(',')
            .map { it.trim().lowercase() }
            .mapNotNull { name -> PROVIDER_NAMES.firstOrNull { (key, _) -> key in name }?.second }
    }
}

/** [inProcess]（同じプロセス内の実行）と [gradle] を入力で切り替える実行系。N は同じプロセス内だけなので使わない。 */
internal class RoutingRunner(
    private val inProcess: EngineRunner,
    private val gradle: EngineRunner,
) : EngineRunner {
    override val engine: EngineKind = inProcess.engine

    override fun run(input: DiffInput): EngineRun = if (input.needsGradle()) gradle.run(input) else inProcess.run(input)
}

/** 動かせないことを返すだけの実行系。Gradle で流す入力で N を飛ばすのに使う（N は同じプロセス内だけ）。 */
internal class UnavailableRunner(
    override val engine: EngineKind,
    private val reason: String,
) : EngineRunner {
    override fun run(input: DiffInput): EngineRun = EngineRun.Unavailable(engine, reason)
}
