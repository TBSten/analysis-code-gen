package me.tbsten.analysis.code.gen.e2e.perf

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import me.tbsten.analysis.code.gen.e2e.support.BenchSide
import me.tbsten.analysis.code.gen.e2e.support.MEASURED_RUNS
import me.tbsten.analysis.code.gen.e2e.support.SampleEngine
import me.tbsten.analysis.code.gen.e2e.support.WARMUP_RUNS
import me.tbsten.analysis.code.gen.e2e.support.benchRunner
import me.tbsten.analysis.code.gen.e2e.support.copyFixtureDir
import me.tbsten.analysis.code.gen.e2e.support.dedicatedDaemon
import me.tbsten.analysis.code.gen.e2e.support.fullCodegenSide
import me.tbsten.analysis.code.gen.e2e.support.generateLarge
import me.tbsten.analysis.code.gen.e2e.support.measureFullCodegen
import me.tbsten.analysis.code.gen.e2e.support.measurePaired
import me.tbsten.analysis.code.gen.e2e.support.recordBench
import me.tbsten.analysis.code.gen.e2e.support.repoRoot
import me.tbsten.analysis.code.gen.e2e.support.shouldNotBeSlowerThan
import me.tbsten.analysis.code.gen.e2e.support.stopAllMarkedDaemons
import me.tbsten.analysis.code.gen.e2e.support.stopDaemons
import me.tbsten.analysis.code.gen.e2e.support.traceEnvironmentReuse
import me.tbsten.analysis.code.gen.e2e.support.OpTraceSide
import me.tbsten.analysis.code.gen.e2e.support.traceGradleOperationMediansInterleaved
import me.tbsten.analysis.code.gen.e2e.support.traceGradleOperations
import me.tbsten.analysis.code.gen.testfoundation.BenchSpec
import java.io.File
import java.nio.file.Files

// 5.25 性能（PERF）。基準: 同じ Processor（Bridge 版）・同じ入力・同じマシンで KSP2 を 100% として 100% 以下
// （ウォームアップ後 10 回計測の中央値）。75% はストレッチ目標として build/acg/bench に残して表示するだけ。計測の決まりは ADR-037。
// K と B は交互に計測する（ADR-129。期待値は変えず、ランナーの負荷のずれが片側だけに乗らないようにする）
// Processor はテスト用 Processor（TP-*）の KSP 版。F-* の build.ksp.gradle.kts（K）と build.bridge.gradle.kts（B）が同じ TP を使う

/**
 * K と B を同じ実行の中で交互に計測し、B が K 以下であることを確かめる（ADR-129）。
 * [side] は 1 つのエンジンの片側（そのエンジン専用のディレクトリを持つ）を作る
 */
private fun bridgeShouldNotBeSlowerThanKsp2(
    caseId: String,
    runs: Int = MEASURED_RUNS,
    blockRuns: Int = 1,
    warmup: Int = WARMUP_RUNS,
    tieMillis: Double = 0.0,
    subject: SampleEngine = SampleEngine.Bridge,
    side: (SampleEngine) -> BenchSide,
) {
    try {
        val (b, k) = measurePaired(side(subject), side(SampleEngine.Ksp2), warmup = warmup, runs = runs, blockRuns = blockRuns)
        shouldNotBeSlowerThan(caseId, b, k, tieMillis)
    } finally {
        stopAllMarkedDaemons()
    }
}

/**
 * 増分の片側: 変更を当てる・戻すを交互に繰り返し、毎回の [task]（clean しない）を計測する。
 * ⭐️ 計測回数が奇数だと変更を当てたまま終わり、次の計測が変更済みの状態から始まる（変更が二重になって落ちる）ので、終わりに戻す（ADR-104）
 */
private fun incrementalSide(
    projectDir: File,
    engine: SampleEngine,
    label: String,
    task: String = "acgCodegen",
    traceOperations: Boolean = false,
    apply: () -> Unit,
    revert: () -> Unit,
): BenchSide {
    var applied = false
    return BenchSide(
        label = "$label/$engine",
        prepare = { benchRunner(projectDir, engine, "clean", task).build() },
        finish = {
            if (applied) {
                revert()
                applied = false
            }
            if (engine == SampleEngine.Bridge) {
                // 計測のあとで、変更を当てた・戻したビルドが環境を使い回せたか（作り直したか）を build/acg/bench/environment.txt に残す（ADR-143）
                // 直前のビルドと違う状態にしてから流す（同じ状態では UP-TO-DATE で、環境の行が出ない）
                apply()
                benchRunner(projectDir, engine, task).build()
                revert()
                traceEnvironmentReuse("$label revert", benchRunner(projectDir, engine, task))
                apply()
                traceEnvironmentReuse("$label apply", benchRunner(projectDir, engine, task))
                revert()
                benchRunner(projectDir, engine, task).build()
            }
            if (traceOperations) {
                // ⭐️ Gradle 側の固定費の内訳（ADR-147）。変更を当てた 1 回を K・B どちらも残す。比の判定には使わない
                repeat(3) {
                    apply()
                    traceGradleOperations("$label apply/$engine", benchRunner(projectDir, engine, task))
                    revert()
                    benchRunner(projectDir, engine, task).build()
                }
            }
        },
    ) {
        if (applied) revert() else apply()
        applied = !applied
        benchRunner(projectDir, engine, task).build()
    }
}

/** F-LARGE の中の 1 ファイル（決まった位置のもの）。 */
private fun File.someSource(): File =
    walkTopDown().filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }.sortedBy { it.path }.elementAt(
        7,
    )

/** エンジンごとのディレクトリ（K と B は別のコピーで動かす。[BenchSide] の説明を参照）。 */
private class PerEngine(private val make: () -> File) {
    private val values = mutableMapOf<SampleEngine, File>()

    /** 初めて取り出すときに作り、そのディレクトリ専用の daemon を割り当てる（K と B は別の daemon で動かす）。 */
    operator fun get(engine: SampleEngine): File = values.getOrPut(engine) { make().also(::dedicatedDaemon) }
}

/** PERF-08 のウォームアップ（片側のビルド回数）。daemon と TestKit が定常状態（床）になるまで約 140 ビルドかかるので余裕を持たせる（ADR-175）。 */
private const val PERF08_WARMUP_RUNS = 200

/**
 * PERF-08 の引き分けの幅（ms）。B と K の no-op は実力が同じ（Gradle の固定費が大半）で、中央値が 0.5ms ずれるだけで 1.0 を超える。
 * 回ごとの値の刻み（1ms）以内の差は引き分けとして合格にする（てべすてん、2026-12-11。ADR-181）。B が 1ms を超えて遅いときは今までどおり比で落とす
 */
private const val PERF08_TIE_MILLIS = 1.0

class PerformanceBenchTest : BenchSpec({
    case("PERF-01", "Cold start（プロセス・ClassLoader・AA 環境の初期化）が KSP2 以下") {
        val dirs = PerEngine { copyFixtureDir("jvm") }
        bridgeShouldNotBeSlowerThanKsp2("PERF-01") { engine ->
            // 毎回 daemon を止めてから流す。依存のキャッシュは残るので、差はプロセスと初期化の時間になる
            BenchSide("F-JVM cold/$engine") {
                stopDaemons(dirs[engine])
                benchRunner(dirs[engine], engine, "clean", "acgCodegen").build()
            }
        }
    }

    case("PERF-02", "Warm start（Worker 再利用時）が KSP2 以下") {
        val dirs = PerEngine { copyFixtureDir("jvm") }
        bridgeShouldNotBeSlowerThanKsp2("PERF-02") { engine -> fullCodegenSide(dirs[engine], engine, "F-JVM warm/$engine") }
    }

    case("PERF-03", "全件処理（F-LARGE 1,000 ファイル）が KSP2 以下") {
        val dirs = PerEngine { generateLarge(files = 1000) }
        bridgeShouldNotBeSlowerThanKsp2("PERF-03") { engine -> fullCodegenSide(dirs[engine], engine, "F-LARGE-1000/$engine") }
    }

    case("PERF-04", "5 ラウンドの連鎖が KSP2 以下") {
        // F-JVM に TP-Chain の起点（depth = 5）を 20 個足す。1 つの起点からラウンドごとに 1 段ずつ、5 ラウンド続く
        val chains =
            (1..20).joinToString("\n") { "@me.tbsten.analysis.code.gen.tp.Chain(depth = 5) class PerfChainRoot$it" }
        val dirs =
            PerEngine {
                copyFixtureDir("jvm").also {
                    it
                        .resolve(
                            "src/main/kotlin/fixture/PerfChains.kt",
                        ).apply { parentFile.mkdirs() }
                        .writeText("package fixture\n\n$chains\n")
                }
            }
        bridgeShouldNotBeSlowerThanKsp2("PERF-04") { engine ->
            val dir = dirs[engine]
            val base = fullCodegenSide(dir, engine, "F-JVM chain5/$engine")
            BenchSide(base.label, finish = {
                // 本当に 5 段できている（連鎖が途中で止まって速く見えるのを防ぐ）
                val generated =
                    dir
                        .walkTopDown()
                        .filter { it.isFile && it.name.startsWith("PerfChainRoot1Chain") }
                        .map { it.nameWithoutExtension }
                        .toSet()
                generated shouldBe (1..5).map { "PerfChainRoot1Chain$it" }.toSet()
            }, run = base.run)
        }
    }

    case("PERF-05", "1 ファイル変更・追加・削除・依存先変更の増分処理が KSP2 以下") {
        val larges = PerEngine { generateLarge(files = 1000) }

        fun largeSide(
            engine: SampleEngine,
            label: String,
            apply: (target: File, original: String) -> Unit,
            revert: (target: File, original: String) -> Unit,
        ): BenchSide {
            val target = larges[engine].someSource()
            val original = target.readText()
            return incrementalSide(
                larges[engine],
                engine,
                label,
                apply = { apply(target, original) },
                revert = { revert(target, original) },
            )
        }

        bridgeShouldNotBeSlowerThanKsp2("PERF-05") { engine ->
            largeSide(engine, "modify", apply = { t, _ -> t.appendText("\nfun perfModified() = 1\n") }, revert = { t, o -> t.writeText(o) })
        }
        bridgeShouldNotBeSlowerThanKsp2("PERF-05") { engine ->
            val added = larges[engine].someSource().resolveSibling("PerfAdded.kt")
            largeSide(engine, "add", apply = { _, o ->
                val pkg = o.lineSequence().first { it.startsWith("package ") }.removePrefix("package ")
                added.writeText("package $pkg\n\nclass PerfAdded\n")
            }, revert = { _, _ -> added.delete() })
        }
        bridgeShouldNotBeSlowerThanKsp2("PERF-05") { engine ->
            largeSide(engine, "delete", apply = { t, _ -> t.delete() }, revert = { t, o -> t.writeText(o) })
        }
        // 依存先変更: F-JVM-MULTI の :lib を変え、:app の生成を計測する
        val multis = PerEngine { copyFixtureDir("jvm-multi") }
        // 診断（一時）: K と B を交互に、操作トレース付きで 30 回ずつ流し、操作ごとの中央値を並べる
        run {
            val engines = listOf(SampleEngine.Bridge, SampleEngine.Ksp2)

            fun libFileOf(e: SampleEngine) = multis[e].resolve("lib/src/main/kotlin").walkTopDown().first { it.isFile && it.extension == "kt" }
            val originals = engines.associateWith { libFileOf(it).readText() }
            try {
                for (e in engines) benchRunner(multis[e], e, "clean", ":app:acgCodegen").build()
                traceGradleOperationMediansInterleaved(
                    runs = 30,
                    warmup = 8,
                    sides =
                        engines.map { e ->
                            OpTraceSide(
                                "dependency apply/$e",
                                apply = { libFileOf(e).appendText("\nfun perfLibChanged() = 1\n") },
                                revert = { libFileOf(e).writeText(originals.getValue(e)) },
                                runner = { benchRunner(multis[e], e, ":app:acgCodegen") },
                            )
                        },
                )
            } finally {
                for ((e, o) in originals) libFileOf(e).writeText(o)
            }
        }
        bridgeShouldNotBeSlowerThanKsp2("PERF-05") { engine ->
            val libFile = multis[engine].resolve("lib/src/main/kotlin").walkTopDown().first { it.isFile && it.extension == "kt" }
            val libOriginal = libFile.readText()
            incrementalSide(
                multis[engine],
                engine,
                "dependency",
                task = ":app:acgCodegen",
                traceOperations = true,
                apply = { libFile.appendText("\nfun perfLibChanged() = 1\n") },
                revert = { libFile.writeText(libOriginal) },
            )
        }
    }

    case("PERF-06", "大規模（5,000 ファイル・依存 300 個）の全件処理が KSP2 以下") {
        val dirs = PerEngine { generateLarge(files = 5000, deps = 300) }
        bridgeShouldNotBeSlowerThanKsp2("PERF-06") { engine -> fullCodegenSide(dirs[engine], engine, "F-LARGE-5000-deps300/$engine") }
    }

    case("PERF-07", "KMP（共通 + 3 プラットフォーム）の合計時間が KSP2 以下") {
        // F-KMP の commonMain・jvm・js・linuxX64 の生成タスクだけを集約して計測する（Apple は mac ランナーが要るので入れない）
        val dirs = PerEngine { copyFixtureDir("kmp") }
        val filter =
            mapOf(
                SampleEngine.Ksp2 to "ksp(CommonMainKotlinMetadata|KotlinJvm|KotlinJs|KotlinLinuxX64)",
                // CommonMain の実行単位は SourceSet 単位、プラットフォームは Compilation 単位（ADR-049）。
                // プラットフォームの main にも SourceSet 単位のタスク（入力は空）があるので、名前で 4 つに絞る
                SampleEngine.Bridge to "analysisCodeGen(CommonMainSourceSet|(JvmMain|JsMain|LinuxX64Main)Compilation)",
            )
        bridgeShouldNotBeSlowerThanKsp2("PERF-07") { engine ->
            BenchSide("F-KMP common+3/$engine", finish = {
                if (engine == SampleEngine.Bridge) {
                    traceEnvironmentReuse(
                        "PERF-07 $engine",
                        benchRunner(dirs[engine], engine, "clean", "acgCodegen", "-Pacg.bench.tasks=${filter.getValue(engine)}"),
                    )
                }
            }) {
                val result =
                    benchRunner(
                        dirs[engine],
                        engine,
                        "clean",
                        "acgCodegen",
                        "-Pacg.bench.tasks=${filter.getValue(engine)}",
                    ).build()
                // 4 つの実行単位すべてが動いている（絞り込みの正規表現が外れて空振りするのを防ぐ）
                result.tasks.count { t -> Regex(".*:${filter.getValue(engine)}").matches(t.path) } shouldBe 4
            }
        }
    }

    case("PERF-08", "no-op ビルドのオーバーヘッドが KSP2 以下") {
        val dirs = PerEngine { copyFixtureDir("jvm") }
        // ⭐️ no-op は 1 回が 50ms 前後で、別の daemon に移った直後の 1 回が約 +120ms 遅い（ADR-160）。ブロックで流して移った直後を数えない
        // ⭐️ 計測は定常状態（床）だけにする（ADR-175）。床でも B と K は同じなので、差が 1ms 以内は引き分けで合格（ADR-181）
        bridgeShouldNotBeSlowerThanKsp2(
            "PERF-08",
            runs = 100,
            blockRuns = 5,
            warmup = PERF08_WARMUP_RUNS,
            tieMillis = PERF08_TIE_MILLIS,
        ) { engine ->
            BenchSide(
                "F-JVM no-op/$engine",
                prepare = { benchRunner(dirs[engine], engine, "clean", "acgCodegen").build() },
                // 計測のあとで、no-op ビルドの内訳を gradle-ops.txt に残す（B と K のどちらが何に時間を使っているか見る。判定には使わない）
                finish = { repeat(3) { traceGradleOperations("no-op/$engine #$it", benchRunner(dirs[engine], engine, "acgCodegen")) } },
            ) {
                val result = benchRunner(dirs[engine], engine, "acgCodegen").build()
                // 何も変えていないので、生成タスクは UP-TO-DATE のはず
                result.output shouldContain "UP-TO-DATE"
            }
        }
    }

    case(
        "PERF-09",
        "同じ処理を Native 版で書いたとき、Bridge 版より速い（Bridge のオーバーヘッドを計測して表示）",
    ) {
        // TP-* の Native 版と KSP 版は同じ生成物を作る（ADR-027）。TP-Body は KSP 版が無いので両側から外す
        val dir = generateLarge(files = 1000)
        val native = measureFullCodegen(dir, SampleEngine.Native, "F-LARGE-1000/Native")
        val bridge = measureFullCodegen(dir, SampleEngine.Bridge, "F-LARGE-1000/Bridge")
        val ratio = native.medianMillis / bridge.medianMillis
        recordBench("PERF-09", native, bridge, ratio)
        withClue("Native ${native.medianMillis}ms / Bridge ${bridge.medianMillis}ms") { ratio shouldBeLessThan 1.0 }
    }

    case("PERF-11", "Native 版の全件処理（F-LARGE 1,000 ファイル）が KSP2 以下（end-to-end の KSP2 比）") {
        // 候補 CB-7（ADR-169）。設計書 13.3「KSP2 vs analysisCodeGen Native」。TP-* の Native 版と KSP 版は同じ生成物を作る（ADR-027）ので、
        // PERF-03（Bridge の KSP2 比）と同じ入力・同じ計測（K と交互、ADR-129）で、Native を KSP2 と比べる
        val dirs = PerEngine { generateLarge(files = 1000) }
        bridgeShouldNotBeSlowerThanKsp2("PERF-11", subject = SampleEngine.Native) { engine ->
            fullCodegenSide(dirs[engine], engine, "F-LARGE-1000/$engine")
        }
    }

    case("PERF-10", "CI で前回の基準より 10% 以上遅くなったら失敗する（退行検出が動いている）") {
        // 退行検出: scripts/bench/check_regression.py <基準.tsv> <今回.tsv>。ケースごとの中央値を比べ、10% 以上遅いものがあれば終了コード 1
        val script = repoRoot.resolve("scripts/bench/check_regression.py")
        val work = Files.createTempDirectory("acg-bench-regression").toFile()
        val header = "case\tsubject\tbaseline\tsubjectMedianMs\tbaselineMedianMs\tratio\n"
        val base = work.resolve("base.tsv").apply { writeText(header + "PERF-03\tB\tK\t1000\t1100\t0.9091\n") }

        fun check(currentMs: Int): Int {
            val current = work.resolve("current-$currentMs.tsv").apply { writeText(header + "PERF-03\tB\tK\t$currentMs\t1100\t0\n") }
            val process =
                ProcessBuilder(
                    "python3",
                    script.absolutePath,
                    base.absolutePath,
                    current.absolutePath,
                ).redirectErrorStream(true).start()
            process.inputStream.bufferedReader().readText()
            return process.waitFor()
        }
        check(1000) shouldBe 0
        check(1099) shouldBe 0
        check(1100) shouldBe 1 // ちょうど 10% 遅い
        check(1500) shouldBe 1
        // CI の定期ベンチがこの script を呼んでいる（呼ばれていなければ検出は動いていない）
        repoRoot
            .resolve(
                ".github/workflows",
            ).listFiles()
            .orEmpty()
            .any { it.readText().contains("scripts/bench/check_regression.py") } shouldBe
            true
    }
})
