package me.tbsten.analysis.code.gen.e2e.support

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import java.io.File
import java.nio.file.Files

// ACG-46 の補助（PERF・MEM・RW-ALL-P1）。計測の決まりは ADR-037
// - 「同じ Processor・同じ入力・同じマシン」で K（KSP2）を 100% とし、比べる側が 100% 以下か
// - ウォームアップ 3 回のあと 10 回計測した中央値（一覧 5.25）
// - 計測するのは `clean acgCodegen` の壁時計。acgCodegen は初期化スクリプトが足す集約タスクで、その実行系の
//   生成タスク（テスト用を除く）すべてに依存する。Gradle 自体の固定の手間は両側に同じだけ入るので「100% 以下か」の判定は変わらない
//   （75% のストレッチ目標の表示だけは固定の手間の分だけ 100% 寄りになる）

/** 生成タスクの集約・ヒープの計測タスクを足す初期化スクリプト。構成キャッシュと両立する書き方にする。 */
private val INIT_SCRIPT =
    """
    allprojects {
        val engine = providers.gradleProperty("acg.fixture.engine").getOrElse("native")
        val prefix = if (engine == "ksp") "ksp" else "analysisCodeGen"
        // -Pacg.bench.tasks=<正規表現> で対象の生成タスクを絞る（PERF-07 の「共通 + 3 プラットフォーム」など）
        val only = providers.gradleProperty("acg.bench.tasks").orNull?.let(::Regex)
        val codegen = tasks.register("acgCodegen") {
            group = "acg"
            dependsOn(
                tasks.matching {
                    it.name.startsWith(prefix) && !it.name.contains("Test") && (only == null || only.matches(it.name))
                },
            )
        }
        // ヒープの計測（MEM-02・03）。acgHeapReset → 生成 → acgHeap の順に流す
        val histogram = providers.gradleProperty("acg.heap.histogram").isPresent
        // -Pacg.heap.dump=<ファイル>: GC 後に hprof を書く（手元で持ち越しの内訳を調べる用。CI では付けない）
        val dumpFile = providers.gradleProperty("acg.heap.dump").orNull
        val reset = tasks.register("acgHeapReset") {
            doLast {
                java.lang.management.ManagementFactory.getMemoryPoolMXBeans().forEach { it.resetPeakUsage() }
                val gcs = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()
                System.setProperty("acg.gc.base", gcs.joinToString(",") { it.name + ":" + it.collectionCount + ":" + it.collectionTime })
            }
        }
        tasks.register("acgHeap") {
            mustRunAfter(codegen, reset)
            doLast {
                // GC 後の使用量を測る前に、ビルド中の GC の回数・時間とプールごとのピークを出す（ピークの差がどこから来るか見る。MEM-03）
                val before = (System.getProperty("acg.gc.base") ?: "").split(",").filter { it.isNotEmpty() }.associate { e -> e.split(":").let { it[0] to (it[1].toLong() to it[2].toLong()) } }
                val gcSummary = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().joinToString(" ") {
                    val b = before[it.name] ?: (0L to 0L)
                    it.name.replace(" ", "") + "=" + (it.collectionCount - b.first) + "/" + (it.collectionTime - b.second) + "ms"
                }
                val poolPeaks = java.lang.management.ManagementFactory.getMemoryPoolMXBeans()
                    .filter { it.type == java.lang.management.MemoryType.HEAP }
                    .joinToString(" ") { it.name.replace(" ", "") + "=" + it.peakUsage.used }
                println("ACG_GC " + gcSummary + " pools: " + poolPeaks)
                System.gc()
                val pools = java.lang.management.ManagementFactory.getMemoryPoolMXBeans().filter { it.type == java.lang.management.MemoryType.HEAP }
                val used = pools.sumOf { it.usage.used }
                val peak = pools.sumOf { it.peakUsage.used }
                println("ACG_HEAP used=" + used + " peak=" + peak)
                if (dumpFile != null) {
                    val bean = java.lang.management.ManagementFactory.newPlatformMXBeanProxy(
                        java.lang.management.ManagementFactory.getPlatformMBeanServer(),
                        "com.sun.management:type=HotSpotDiagnostic",
                        com.sun.management.HotSpotDiagnosticMXBean::class.java,
                    )
                    java.io.File(dumpFile).delete()
                    bean.dumpHeap(dumpFile, true)
                }
                // 保持しているものの内訳（生きているオブジェクトのクラスごとの大きさ。上位だけ）。MEM-03 で B が何を持ち越しているか見るため
                if (histogram) {
                    val text = java.lang.management.ManagementFactory.getPlatformMBeanServer().invoke(
                        javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"),
                        "gcClassHistogram",
                        arrayOf<Any>(arrayOf<String>()),
                        arrayOf("[Ljava.lang.String;"),
                    ) as String
                    text.lines().take(60).forEach { println("ACG_HISTO " + it) }
                    // ClassLoader ごとのクラス数（B の方が使用量が多いとき、どのローダーが持っているか見る。MEM-03）。クラスが多い順の上位だけ
                    val loaders = java.lang.management.ManagementFactory.getPlatformMBeanServer().invoke(
                        javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"),
                        "vmClassloaderStats",
                        arrayOf<Any>(arrayOf<String>()),
                        arrayOf("[Ljava.lang.String;"),
                    ) as String
                    loaders.lines()
                        .filter { it.trim().split(Regex("\\s+")).size >= 5 }
                        .sortedByDescending { it.trim().split(Regex("\\s+")).let { c -> c.getOrNull(c.size - 3)?.toLongOrNull() ?: 0L } }
                        .take(25)
                        .forEach { println("ACG_LOADERS " + it) }
                }
            }
        }
        codegen.configure { mustRunAfter(reset) }
    }
    """.trimIndent()

internal val benchInitScript: File by lazy {
    Files.createTempFile("acg-bench", ".init.gradle.kts").toFile().apply {
        writeText(INIT_SCRIPT)
        deleteOnExit()
    }
}

/** 計測結果。[samplesMillis] は計測した回（ウォームアップを除く）の壁時計。 */
internal data class Timing(val label: String, val samplesMillis: List<Long>) {
    val medianMillis: Double
        get() =
            samplesMillis.sorted().let { s ->
                if (s.size % 2 ==
                    1
                ) {
                    s[s.size / 2].toDouble()
                } else {
                    (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
                }
            }
}

internal const val WARMUP_RUNS = 3
internal const val MEASURED_RUNS = 10

/** [block] を [warmup] 回流したあと [runs] 回計測する。 */
internal fun measure(
    label: String,
    warmup: Int = WARMUP_RUNS,
    runs: Int = MEASURED_RUNS,
    block: () -> Unit,
): Timing {
    repeat(warmup) { block() }
    val samples =
        List(runs) {
            val start = System.nanoTime()
            block()
            (System.nanoTime() - start) / 1_000_000
        }
    return Timing(label, samples)
}

/**
 * 交互計測（ADR-129）の片側。[run] が計測する 1 回分（壁時計を測る範囲）。[prepare] は計測の前に 1 回、[finish] は計測のあとに 1 回流す。
 * K と B は別のディレクトリ（コピー）で動かす。同じディレクトリで交互に流すと、エンジンの違いで構成キャッシュのキーが変わり、毎回作り直しになる。
 */
internal class BenchSide(
    val label: String,
    val prepare: () -> Unit = {},
    val finish: () -> Unit = {},
    val run: () -> Unit,
)

/**
 * [subject] と [baseline] を、同じ実行の中で交互に計測する（ADR-129）。
 *
 * 別々のブロックで流すと、共有ランナーの負荷が時間帯でずれたとき、その差が比にそのまま乗る（実測: 同じコードで 0.77〜1.02）。
 * 交互に流せば、ずれは両側に同じだけ乗る。回ごとに先に流す側も入れ替えて、先に流す側が有利・不利になる偏りを消す。
 * 判定は今までと同じ（ウォームアップ [warmup] 回のあと [runs] 回の中央値の比が 1.0 以下）。
 */
internal fun measurePaired(
    subject: BenchSide,
    baseline: BenchSide,
    warmup: Int = WARMUP_RUNS,
    runs: Int = MEASURED_RUNS,
    blockRuns: Int = 1,
): Pair<Timing, Timing> {
    fun timed(side: BenchSide): Long {
        val start = System.nanoTime()
        side.run()
        return (System.nanoTime() - start) / 1_000_000
    }
    subject.prepare()
    baseline.prepare()
    val result =
        try {
            repeat(warmup) {
                baseline.run()
                subject.run()
            }
            val subjectSamples = mutableListOf<Long>()
            val baselineSamples = mutableListOf<Long>()
            if (blockRuns <= 1) {
                repeat(runs) { i ->
                    if (i % 2 == 0) {
                        baselineSamples += timed(baseline)
                        subjectSamples += timed(subject)
                    } else {
                        subjectSamples += timed(subject)
                        baselineSamples += timed(baseline)
                    }
                }
            } else {
                // ⭐️ ブロック計測（ADR-160）: 片側を [blockRuns] 回続けて流してから、もう片側に移る。移った直後の 1 回は流すだけで数えない
                fun block(
                    side: BenchSide,
                    into: MutableList<Long>,
                ) {
                    side.run()
                    repeat(blockRuns) { into += timed(side) }
                }
                repeat((runs + blockRuns - 1) / blockRuns) { round ->
                    if (round % 2 == 0) {
                        block(baseline, baselineSamples)
                        block(subject, subjectSamples)
                    } else {
                        block(subject, subjectSamples)
                        block(baseline, baselineSamples)
                    }
                }
            }
            Timing(subject.label, subjectSamples) to Timing(baseline.label, baselineSamples)
        } catch (e: Throwable) {
            // ⭐️ 計測が落ちたときの finish の失敗は、元の失敗に添える（上書きしない）。
            // PERF-04 の finish は「生成物が 5 段そろっているか」を確かめるので、ビルドが途中で落ちると必ず空で失敗し、
            // 本当の原因（依存を取れなかった、など）を隠していた。元の文面が見えれば、取得失敗は進捗の集計が infra と見分けられる（ADR-149）
            runCatching { subject.finish() }.onFailure(e::addSuppressed)
            runCatching { baseline.finish() }.onFailure(e::addSuppressed)
            throw e
        }
    // 計測が終わったあとの finish の失敗（生成物の確認など）は、そのままケースの失敗にする
    try {
        subject.finish()
    } finally {
        baseline.finish()
    }
    return result
}

/**
 * Cold start・ヒープの計測用に、新しい daemon で始めるための印。[stopDaemons] が付け替える。
 *
 * `-D` のシステムプロパティは daemon の互換判定に使われず、同じ daemon が再利用される。値の違う `-XX` オプションなら別の daemon になる
 */
private const val DAEMON_MARKER = "-XX:ErrorFile=/tmp/acg-bench-daemon-"

// ⭐️ 印はプロジェクトのディレクトリごとに持つ。交互計測（ADR-129）は K と B を別々の daemon で動かす
// （同じ daemon で別のプロジェクトを交互に流すと、daemon が保持するファイルの記録が毎回捨てられ、AA の jar を毎回ハッシュし直して遅くなる）
private val daemonMarkers = java.util.concurrent.ConcurrentHashMap<String, String>()

// ⭐️ daemon の JVM に足す引数（ディレクトリごと）。MEM-03 が若い世代の大きさを固定するのに使う
private val daemonExtraJvmArgs = java.util.concurrent.ConcurrentHashMap<String, String>()

/** [projectDir] 専用の daemon で動かす印を付ける。交互計測で、K と B のディレクトリそれぞれに呼ぶ。 */
internal fun dedicatedDaemon(
    projectDir: File,
    extraJvmArgs: String = "",
) {
    daemonMarkers[projectDir.absolutePath] =
        java.util.UUID
            .randomUUID()
            .toString()
    daemonExtraJvmArgs[projectDir.absolutePath] = extraJvmArgs
}

/** プロジェクトを [engine] で動かす TestKit。初期化スクリプトで acgCodegen・acgHeap を足す。 */
internal fun benchRunner(
    projectDir: File,
    engine: SampleEngine,
    vararg tasks: String,
): GradleRunner =
    GradleRunner
        .create()
        .withProjectDir(projectDir)
        .withArguments(
            tasks.toList() +
                listOf("--init-script", benchInitScript.absolutePath, "--no-build-cache") +
                // 印を付けると、daemon の JVM の引数が変わって別の daemon になる（依存のキャッシュは Gradle ユーザーホームに残る）
                listOfNotNull(
                    daemonMarkers[projectDir.absolutePath]?.let {
                        val extra = daemonExtraJvmArgs[projectDir.absolutePath].orEmpty()
                        "-Dorg.gradle.jvmargs=-Xmx4g $extra -Dfile.encoding=UTF-8 $DAEMON_MARKER$it.log"
                    },
                ) +
                gradleArgs(engine),
        )

/**
 * 計測用の daemon を止め、次の [benchRunner] からは新しい daemon で始める（Cold start の計測。依存のキャッシュは残る）。
 *
 * TestKit は `--stop` を受けないので、印（[DAEMON_MARKER]）を付けた daemon を自分で止め、別の印で次の daemon を起こす。
 */
internal fun stopDaemons(
    projectDir: File,
    extraJvmArgs: String = "",
) {
    killMarkedDaemons()
    dedicatedDaemon(projectDir, extraJvmArgs)
}

/**
 * このテストの親（外側の Gradle daemon）以外の Gradle daemon・Kotlin daemon を止める。CI（`CI=true`）のときだけ。
 * 先のケースが起こした daemon は 1 つ 1GB 前後のまま残り、e2e の分割では 16GB のランナーが 11GB 近くまで埋まる（swap も使う）。
 * そこでリポジトリ全体を入れ子でビルドする VER-06 を流すと、ランナーごと落ちた（「shutdown signal」。2026-12-04 に 4 回）。
 * 止めた daemon は次に必要になったときに起こし直されるだけで、ケースの結果は変わらない。手元（IDE の daemon がある）では何もしない。
 */
internal fun stopOtherBuildDaemons() {
    if (System.getenv("CI") != "true") return
    val mine = generateSequence(ProcessHandle.current()) { it.parent().orElse(null) }.map { it.pid() }.toSet()
    ProcessHandle
        .allProcesses()
        .filter { it.pid() !in mine }
        .filter { p ->
            p
                .info()
                .commandLine()
                .map { it.contains("GradleDaemon") || it.contains("KotlinCompileDaemon") }
                .orElse(false)
        }.forEach { it.destroyForcibly() }
}

/** 印を付けた daemon をすべて止める（交互計測のあと、次のケースにメモリを残さない）。 */
internal fun stopAllMarkedDaemons() = killMarkedDaemons()

private val killOnExit: Unit by lazy { Runtime.getRuntime().addShutdownHook(Thread { killMarkedDaemons() }) }

private fun killMarkedDaemons() {
    ProcessHandle
        .allProcesses()
        .filter { p ->
            p
                .info()
                .commandLine()
                .map { it.contains("GradleDaemon") && it.contains(DAEMON_MARKER) }
                .orElse(false)
        }.forEach { it.destroyForcibly() }
    killOnExit
}

/** 全件処理（`clean acgCodegen`）を 1 回流す片側。 */
internal fun fullCodegenSide(
    projectDir: File,
    engine: SampleEngine,
    label: String,
): BenchSide = BenchSide(label) { benchRunner(projectDir, engine, "clean", "acgCodegen").build() }

/** 全件処理の時間: `clean acgCodegen` を計測する。 */
internal fun measureFullCodegen(
    projectDir: File,
    engine: SampleEngine,
    label: String = "${projectDir.name}/$engine",
): Timing = measure(label) { benchRunner(projectDir, engine, "clean", "acgCodegen").build() }

/** [subject] が [baseline]（KSP2）の 100% 以下。比を build/acg/bench に残す（進捗レポートが 75% のストレッチ目標と並べて表示する）。 */
internal fun shouldNotBeSlowerThan(
    caseId: String,
    subject: Timing,
    baseline: Timing,
    tieMillis: Double = 0.0,
) {
    val ratio = subject.medianMillis / baseline.medianMillis
    recordBench(caseId, subject, baseline, ratio)
    // ⭐️ 中央値の差が [tieMillis] 以内なら引き分けとして合格（ADR-181。PERF-08 だけ 1ms = 回ごとの値の刻み）。比は記録どおり
    val diff = subject.medianMillis - baseline.medianMillis
    withClue(
        "$caseId: ${subject.label} ${subject.medianMillis}ms / ${baseline.label} ${baseline.medianMillis}ms = ${"%.3f".format(ratio)}" +
            if (tieMillis > 0) "（差 ${"%.1f".format(diff)}ms、引き分けは ${tieMillis}ms 以内）" else "",
    ) {
        if (diff > tieMillis) ratio shouldBeLessThanOrEqual 1.0
    }
}

/** `build/acg/bench/results.tsv` に 1 行足す: ケース ID・比べる側・基準・中央値 2 つ・比。 */
internal fun recordBench(
    caseId: String,
    subject: Timing,
    baseline: Timing,
    ratio: Double,
) {
    // ⭐️ 回ごとの値を samples.txt に残す（比が外れたとき、中央値だけでは一部の回の外れか全体のずれか見分けられない。ADR-160）
    repoRoot.resolve("build/acg/bench/samples.txt").apply { parentFile.mkdirs() }.appendText(
        "$caseId ${subject.label}=${subject.samplesMillis} ${baseline.label}=${baseline.samplesMillis}\n",
    )
    val file = repoRoot.resolve("build/acg/bench/results.tsv")
    file.parentFile.mkdirs()
    if (!file.exists()) file.writeText("case\tsubject\tbaseline\tsubjectMedianMs\tbaselineMedianMs\tratio\n")
    file.appendText(
        "$caseId\t${subject.label}\t${baseline.label}\t${subject.medianMillis}\t${baseline.medianMillis}\t${"%.4f".format(ratio)}\n",
    )
}

/**
 * 計測のあとに 1 回だけ（計測には含めない）`--info` で流し、エンジンの ClassLoader と解析環境の使い回し（ADR-039・140）を
 * `build/acg/bench/environment.txt` に書く。比が思ったほど出ないときに、使い回せていないのか、使い回しても速くならないのかを切り分けるため。
 */
internal fun traceEnvironmentReuse(
    label: String,
    runner: GradleRunner,
) {
    val output = runner.withArguments(runner.arguments + "--info").build().output
    val lines =
        output
            .lines()
            .filter {
                "engineClassLoader=" in it || "environment=" in it || "elapsedMs=" in it || "plan=" in it
            }.map { it.substringAfter("analysisCodeGen[") }
    val file = repoRoot.resolve("build/acg/bench/environment.txt")
    file.parentFile.mkdirs()
    file.appendText("## $label\n" + lines.joinToString("\n") + "\n")
}

/** `acgHeap` が出した、ビルド中の GC の回数と時間・プールごとのピーク（1 行）。 */
internal fun BuildResult.gcSummary(): String = output.lines().lastOrNull { it.startsWith("ACG_GC ") }.orEmpty()

/** `acgHeap` が出した、生きているオブジェクトのクラスごとの内訳（`-Pacg.heap.histogram` を付けたときだけ）。 */
internal fun BuildResult.heapHistogram(): String =
    output
        .lines()
        .filter { it.startsWith("ACG_HISTO ") || it.startsWith("ACG_LOADERS ") }
        .joinToString("\n") { it.removePrefix("ACG_HISTO ") }

/**
 * 1 回のビルドの内訳（Gradle の操作ごとの所要時間）を `build/acg/bench/gradle-ops.txt` に残す（ADR-147）。
 * 比（PERF-05 dependency など）が 1.0 前後で揺れるとき、Gradle 側の固定費のどこを B と K のどちらが多く払っているかを、
 * 手元ではなく CI のランナーの上で見るため。判定には使わない。
 *
 * Gradle の組み込みの操作トレース（`-Dorg.gradle.internal.operations.trace`）を読む。小さい操作（3ms 未満）は省く。
 */
internal fun traceGradleOperations(
    label: String,
    runner: GradleRunner,
) {
    val durations = runTracedBuild(runner)
    if (durations.isEmpty()) return
    val origin = durations.minOf { it.first }
    val file = repoRoot.resolve("build/acg/bench/gradle-ops.txt")
    file.parentFile.mkdirs()
    file.appendText(
        "## $label\n" +
            durations
                .filter { it.second >= 3 }
                .sortedBy { it.first }
                .joinToString("\n", postfix = "\n") { (s, d, n) -> "%5d +%4d %s".format(s - origin, d, n.take(120)) },
    )
}

/** 操作トレース付きで 1 回流し、（開始, 所要 ms, 名前）の一覧を返す。 */
private fun runTracedBuild(runner: GradleRunner): List<Triple<Long, Long, String>> {
    return runTracedBuildInner(runner)
}

/** 直近の [runTracedBuild] の壁時計（ミリ秒。診断用）。 */
private var lastTracedWallMillis = 0L

private fun runTracedBuildInner(runner: GradleRunner): List<Triple<Long, Long, String>> {
    val marker = Files.createTempFile("acg-ops", "").toFile()
    marker.delete()
    val prefix = marker.absolutePath
    val traced = runner.arguments + "-Dorg.gradle.internal.operations.trace=$prefix"
    val wallStart = System.nanoTime()
    runner.withArguments(traced).build()
    lastTracedWallMillis = (System.nanoTime() - wallStart) / 1_000_000
    val logFile = File("$prefix-log.txt")
    if (!logFile.isFile) return emptyList()
    val names = HashMap<Long, String>()
    val starts = HashMap<Long, Long>()
    val durations = mutableListOf<Triple<Long, Long, String>>()
    logFile.forEachLine { line ->
        val obj = runCatching { Json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: return@forEachLine

        fun field(key: String) = (obj[key] as? JsonPrimitive)?.content

        val id = field("id")?.toLongOrNull() ?: return@forEachLine
        val start = field("startTime")?.toLongOrNull()
        val end = field("endTime")?.toLongOrNull()
        val name = field("displayName")
        if (start != null && name != null) {
            names[id] = name
            starts[id] = start
        } else if (end != null) {
            val s = starts[id] ?: return@forEachLine
            durations += Triple(s, end - s, names.getValue(id))
        }
    }
    logFile.delete()
    return durations
}

/** 診断（判定には使わない）: 計測の本番のビルドを 1 回ずつトレースして集め、[dumpCollectedOps] で操作ごとの中央値を書く。 */
private val collectedOps = linkedMapOf<String, LinkedHashMap<String, MutableList<Long>>>()
private val collectedWalls = linkedMapOf<String, MutableList<Long>>()

internal fun tracedBuildCollected(
    key: String,
    runner: GradleRunner,
) {
    val durations = runTracedBuild(runner)
    collectedWalls.getOrPut(key) { mutableListOf() } += lastTracedWallMillis
    val byName = collectedOps.getOrPut(key) { linkedMapOf() }
    durations.forEach { (_, d, n) -> byName.getOrPut(n.take(100)) { mutableListOf() } += d }
}

internal fun dumpCollectedOps(prefix: String) {
    fun median(v: List<Long>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2].toDouble() else (it[it.size / 2 - 1] + it[it.size / 2]) / 2.0 }
    val file = repoRoot.resolve("build/acg/bench/gradle-ops.txt")
    file.parentFile.mkdirs()
    for ((key, names) in collectedOps.filterKeys { it.startsWith(prefix) }) {
        file.appendText(
            "## 計測の本番 $key n=${collectedWalls.getValue(key).size} 壁時計の中央値=${median(collectedWalls.getValue(key))} 壁時計=${collectedWalls.getValue(key)}\n" +
                names.entries
                    .filter { median(it.value) >= 3 && it.key.let { n -> n.startsWith("Task :") || n == "Run build" || n.startsWith("Load configuration") || n.startsWith("Check configuration") || "WorkAction" in n || "KspAAWorker" in n || "BuildToolsApi" in n } }
                    .joinToString("\n", postfix = "\n") { (n, v) -> "  +%5.1f (n=%d) %s".format(median(v), v.size, n) },
        )
    }
}

/** [traceGradleOperationMediansInterleaved] の片側。[apply] で変更を当て、[revert] で戻す。 */
internal class OpTraceSide(
    val label: String,
    val apply: () -> Unit,
    val revert: () -> Unit,
    val runner: () -> GradleRunner,
)

/**
 * 診断（判定には使わない）: [sides] を交互に、操作トレース付きで [runs] 回ずつ流し、操作ごとの所要時間の中央値を
 * `build/acg/bench/gradle-ops.txt` に並べる。K と B を別々の時間帯に流すと、ランナーの状態の違いが内訳の差に混ざるので、同じ時間帯で交互に流す。
 */
internal fun traceGradleOperationMediansInterleaved(
    runs: Int,
    warmup: Int,
    sides: List<OpTraceSide>,
) {
    /** 変更を当てるビルドと戻すビルドの両方をトレースする（片方だけだと、Bench の中央値と合わない。戻す側が遅いことがある）。 */
    fun one(
        side: OpTraceSide,
        traced: Boolean,
    ): Pair<List<Triple<Long, Long, String>>, List<Triple<Long, Long, String>>> {
        side.apply()
        val applied = if (traced) runTracedBuild(side.runner()) else emptyList<Triple<Long, Long, String>>().also { side.runner().build() }
        side.revert()
        val reverted = if (traced) runTracedBuild(side.runner()) else emptyList<Triple<Long, Long, String>>().also { side.runner().build() }
        return applied to reverted
    }
    repeat(warmup) { sides.forEach { one(it, traced = false) } }
    val labels = sides.flatMap { listOf("${it.label} apply", "${it.label} revert") }
    val byName = labels.associateWith { linkedMapOf<String, MutableList<Long>>() }
    val startsByName = labels.associateWith { HashMap<String, MutableList<Long>>() }
    val walls = labels.associateWith { mutableListOf<Long>() }
    val plainWalls = labels.associateWith { mutableListOf<Long>() }

    fun record(
        label: String,
        durations: List<Triple<Long, Long, String>>,
    ) {
        val origin = durations.minOfOrNull { it.first } ?: return
        durations.forEach { (s, d, n) ->
            val key = n.take(100)
            byName.getValue(label).getOrPut(key) { mutableListOf() } += d
            startsByName.getValue(label).getOrPut(key) { mutableListOf() } += s - origin
        }
        walls.getValue(label) += lastTracedWallMillis
    }
    repeat(runs) { i ->
        for (side in if (i % 2 == 0) sides else sides.reversed()) {
            // 計測と同じ形の（トレース無しの）壁時計も取る: 変更を当てる・戻すを 1 回ずつ
            val t0 = System.nanoTime()
            side.apply()
            side.runner().build()
            val t1 = System.nanoTime()
            side.revert()
            side.runner().build()
            val t2 = System.nanoTime()
            plainWalls.getValue("${side.label} apply") += (t1 - t0) / 1_000_000
            plainWalls.getValue("${side.label} revert") += (t2 - t1) / 1_000_000
            val (applied, reverted) = one(side, traced = true)
            record("${side.label} apply", applied)
            record("${side.label} revert", reverted)
        }
    }

    fun median(v: List<Long>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2].toDouble() else (it[it.size / 2 - 1] + it[it.size / 2]) / 2.0 }
    val file = repoRoot.resolve("build/acg/bench/gradle-ops.txt")
    file.parentFile.mkdirs()
    for (label in labels) {
        val names = byName.getValue(label)
        val starts = startsByName.getValue(label)
        file.appendText(
            "## $label median of $runs（交互）壁時計（トレース有り）=${median(walls.getValue(label))} 壁時計（トレース無し）=${median(plainWalls.getValue(label))}\n" +
                names.entries
                    .filter { median(it.value) >= 3 }
                    .sortedBy { median(starts.getValue(it.key)) }
                    .joinToString("\n", postfix = "\n") { (n, v) -> "%5.0f +%5.1f (n=%d) %s".format(median(starts.getValue(n)), median(v), v.size, n) },
        )
    }
}

/** `acgHeap` の出力から（使用中, ピーク）のバイト数を読む。 */
internal fun BuildResult.heap(): Pair<Long, Long> {
    val m = Regex("""ACG_HEAP used=(\d+) peak=(\d+)""").findAll(output).lastOrNull() ?: error("acgHeap の出力が無い:\n$output")
    return m.groupValues[1].toLong() to m.groupValues[2].toLong()
}

/** F-* フィクスチャ（test/fixtures/projects/<name>）を一時ディレクトリに写す。 */
internal fun copyFixtureDir(name: String): File {
    val source = repoRoot.resolve("test/fixtures/projects/$name")
    check(source.isDirectory) { "フィクスチャ $name が無い" }
    return Files.createTempDirectory("acg-fixture-$name").toFile().also { copyProject(source, it) }
}

/** F-LARGE を生成して写す（test/fixtures/scripts/gen_large.py）。 */
internal fun generateLarge(
    files: Int,
    deps: Int = 0,
): File {
    val out = Files.createTempDirectory("acg-large-$files").toFile()
    val args = mutableListOf("python3", "test/fixtures/scripts/gen_large.py", "--files", "$files", "--out", out.absolutePath)
    if (deps > 0) args += listOf("--deps", "$deps")
    val process = ProcessBuilder(args).directory(repoRoot).redirectErrorStream(true).start()
    val log = process.inputStream.bufferedReader().readText()
    check(process.waitFor() == 0) { "gen_large.py が失敗:\n$log" }
    return out
}
