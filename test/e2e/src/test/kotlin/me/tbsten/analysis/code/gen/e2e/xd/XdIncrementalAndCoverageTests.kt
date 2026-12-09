package me.tbsten.analysis.code.gen.e2e.xd

import io.kotest.assertions.withClue
import io.kotest.core.NamedTag
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.filter
import me.tbsten.analysis.code.gen.e2e.support.CoverageLabels
import me.tbsten.analysis.code.gen.e2e.support.catalog
import me.tbsten.analysis.code.gen.e2e.support.loadRealKspProvider
import me.tbsten.analysis.code.gen.e2e.support.repoRoot
import me.tbsten.analysis.code.gen.pbt.change.BuildState
import me.tbsten.analysis.code.gen.pbt.change.ChangeOp
import me.tbsten.analysis.code.gen.pbt.change.changeHistory
import me.tbsten.analysis.code.gen.pbt.processor.OptionTable
import me.tbsten.analysis.code.gen.pbt.processor.Pairwise
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorSet
import me.tbsten.analysis.code.gen.pbt.run.Shards
import me.tbsten.analysis.code.gen.pbt.run.acgCheckAll
import me.tbsten.analysis.code.gen.pbt.source.render
import me.tbsten.analysis.code.gen.testfoundation.PbtSpec
import me.tbsten.analysis.code.gen.testfoundation.UnitSpec
import me.tbsten.analysis.code.gen.testing.CodegenTestSpec
import me.tbsten.analysis.code.gen.testing.TestEngine
import me.tbsten.analysis.code.gen.testing.runCodegenScenario
import me.tbsten.analysis.code.gen.testing.runCodegenTest
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

// XD-09（状態機械 PBT）と XD-11（24 時間の網羅率）。決まりは ADR-037

/** 状態のソース（単一モジュール、SourceSet のソースルートからの相対パス → 中身）。 */
private fun BuildState.sources(): Map<String, String> =
    render(project)
        .modules
        .first()
        .files
        .mapKeys { (p, _) -> p.substringAfter("src/main/kotlin/").substringAfter("src/main/java/") }

private fun CodegenTestSpec.load(state: BuildState) {
    state.sources().forEach { (path, content) -> if (path.endsWith(".java")) java(path, content) else kotlin(path, content) }
    state.processors.order.forEach { ksp(loadRealKspProvider(it)) }
    options.putAll(state.options.values)
}

class XdIncrementalPbtTest : PbtSpec({
    case(
        "XD-09",
        "変更の列（状態機械 PBT）の各ステップで、B の増分結果 = B の最終状態のクリーンビルド = K のクリーンビルド",
    ) {
        // testing のシナリオは途中で Processor を差し替えられないので、Processor の追加・削除を含む列は Gradle の INC 系で見る（ADR-037）
        val histories = Arb.changeHistory().filter { h -> h.ops.none { it is ChangeOp.ToggleProcessor } }
        acgCheckAll("XD-09 B の増分 = B のクリーン = K のクリーン", histories, weight = 2.0) { history ->
            val states = history.states()
            val incremental =
                runCodegenScenario(TestEngine.AnalysisCodegen) {
                    initial { load(states.first()) }
                    states.zipWithNext().forEachIndexed { i, (before, after) ->
                        step("${i + 1}: ${history.ops[i]}") {
                            val old = before.sources()
                            val new = after.sources()
                            (old.keys - new.keys).forEach { delete(it) }
                            new.filter { (p, c) -> old[p] != c }.forEach { (p, c) -> if (p.endsWith(".java")) java(p, c) else kotlin(p, c) }
                            (before.options.values.keys + after.options.values.keys).forEach { k -> option(k, after.options.values[k]) }
                        }
                    }
                }
            incremental.size shouldBe states.size
            incremental.zip(states).forEach { (step, state) ->
                val bClean = runCodegenTest(TestEngine.AnalysisCodegen) { load(state) }
                val kClean = runCodegenTest(TestEngine.Ksp2) { load(state) }
                withClue("${step.stepName}\n$state") {
                    step.result.isSuccess shouldBe kClean.isSuccess
                    step.result.generatedFiles shouldBe bClean.generatedFiles
                    bClean.generatedFiles shouldBe kClean.generatedFiles
                }
            }
        }
    }
})

/** 網羅の記録のディレクトリ名: `<UTC の yyyyMMddHH>-s<区画>[.<区画>]`（記録した時刻と、その回が回した区画。ADR-158）。 */
private val RECORD_NAME = Regex("""(\d{10})-s\d{2}(?:\.\d{2})*""")

/** XD-11 が「その版の一巡で出る」と求める網羅のラベルすべて（パターン・オプション値・オプション値の組・Processor のペア）。 */
internal fun expectedCoverageLabels(): Set<String> =
    buildSet {
        catalog.usable.forEach { add(CoverageLabels.pattern(it.id)) }
        ProcessorId.entries.forEach { id ->
            val specs = OptionTable.of(id)
            specs.forEach { s -> s.values.forEach { v -> add(CoverageLabels.option(s.name, v)) } }
            for (i in specs.indices) {
                for (j in i + 1 until specs.size) {
                    for (a in specs[i].values) {
                        for (b in specs[j].values) {
                            add(
                                CoverageLabels.optionPair(
                                    specs[i].name to a,
                                    specs[j].name to b,
                                ),
                            )
                        }
                    }
                }
            }
        }
        ProcessorSet.singlesAndOrderedPairs().filter { it.order.size == 2 }.forEach { add(CoverageLabels.processorPair(it)) }
    }

/** 決定的な網羅層（XD-04・06・07）の入力の ID すべて。ID は空白区切りで網羅のラベルを持ち、区画は ID 全体の CRC32 % 24（[Shards.of]）。 */
internal fun exhaustiveLayerIds(): List<String> =
    (singleProcessorInputs() + beyondPairsInputs()).map { (set, p) -> coverageId(set, p) } +
        pairInputs().map { (set, p) -> pairCoverageId(set, p) } +
        optionInputs().map { (set, p, o) -> coverageId(set, p, o) }

/** 決定的な網羅層（XD-04・06・07）が、区画をすべて回したときに出すラベルすべて。ランダム層（XD-02）が出すものは数えない。 */
private fun exhaustiveLayerLabels(): Set<String> = exhaustiveLayerIds().flatMap { id -> id.split(' ').filter { it.isNotBlank() } }.toSet()

/** Kotlin の版の一覧（gradle/kotlin-versions.txt）。 */
private fun kotlinVersions(): List<String> =
    repoRoot
        .resolve("gradle/kotlin-versions.txt")
        .readLines()
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }
        .map { it.split(Regex("\\s+")).first() }

/**
 * その版の窓（[windowHours] 時間）の中にある記録が出したラベルすべて。記録は `.pbt-state/coverage/<版>/<時刻>-s<区画>/` の中の tsv。
 * 1 行の先頭の欄は空白区切りで複数のラベルを持てる（XD-04・06・07 の網羅層の ID）。
 */
private fun seenLabels(
    coverageDir: File,
    version: String,
    windowHours: Int,
): Set<String> {
    val hour = DateTimeFormatter.ofPattern("yyyyMMddHH").withZone(ZoneOffset.UTC)
    val window = (0 until windowHours).map { hour.format(Instant.now().minusSeconds(3600L * it)) }.toSet()
    return coverageDir
        .resolve(version)
        .listFiles()
        .orEmpty()
        .filter { it.isDirectory && RECORD_NAME.matchEntire(it.name)?.groupValues?.get(1) in window }
        .flatMap { dir -> dir.listFiles().orEmpty().filter { it.extension == "tsv" } }
        .flatMap { f -> f.readLines().filter { it.isNotBlank() }.flatMap { it.substringBefore('\t').split(' ') } }
        .toSet()
}

/**
 * 足りないラベル [missing] を、網羅層のどの区画を回せば出せるかを、少ない区画で済むように選ぶ（貪欲法。ADR-176）。
 * 区画は入力の ID 全体の CRC32 % 24 で決まり、その区画の入力を全部回すと、その区画の ID が持つラベルがすべて出る。
 * 先頭ほど、足りないラベルをたくさん出す区画。どの ID にも無いラベル（網羅層が出せない配線の抜け）は選ばれず、XD-11 が名指しで落とす。
 */
internal fun shardsToCover(
    missing: Set<String>,
    ids: List<String>,
): List<Int> {
    val perShard = ids.groupBy { Shards.of(it) }.mapValues { (_, v) -> v.flatMap { it.split(' ') }.filter { it in missing }.toSet() }
    val left = missing.toMutableSet()
    val picked = mutableListOf<Int>()
    while (true) {
        val best =
            perShard.filterKeys { it !in picked }.maxWithOrNull(
                compareBy({ (_, labels) -> labels.count { it in left } }, { -it.key }),
            )
        if (best == null || best.value.none { it in left }) break
        picked += best.key
        left -= best.value
    }
    return picked
}

class XdCoverageTest : UnitSpec({
    case(
        "XD-11",
        "Kotlin の版ごとに、その版の一巡（版の数 × 24 時間）の定期実行で、カタログのパターン・オプション値・オプション値の組・Processor のペアの網羅率がすべて 100%",
        // ⭐️ 毎時の xd job（-Pacg.hourly=true）だけが流す。PR の CI には 24 時間ぶんの記録が無い（ADR-126）
        hourly = true,
    ) {
        // 毎時のワークフロー（pbt-hourly.yml）は acgCheckAll / acgCheckExhaustive が書いた網羅の記録（build/pbt/coverage/*.tsv）を
        // .pbt-state/coverage/<Kotlin の版>/<UTC の yyyyMMddHH>-s<区画>/ に写して持ち回る（名前の時刻 = 記録した時刻。ADR-158）。
        // 網羅率は版ごとに独立に数える（ADR-055）。区画は記録の無い組・いちばん古い組から選ぶので、
        // 版の数 × 24 時間の窓の中に全版 × 全区画の記録がそろう。
        // 1 行の先頭の欄は空白区切りで複数のラベルを持てる（XD-04・06・07 の網羅層の ID）
        val versions = kotlinVersions()
        val coverageDir = repoRoot.resolve(".pbt-state/coverage")

        fun seen(version: String): Set<String> = seenLabels(coverageDir, version, versions.size * 24)

        val expected = expectedCoverageLabels()
        // 全ペアの表が本当にすべての組を覆う形になっている（網羅の基準そのものの確認）
        ProcessorId.entries.forEach { id -> Pairwise.cover(OptionTable.of(id).map { it.values.size }).isNotEmpty() shouldBe true }

        val missing = versions.associateWith { (expected - seen(it)).sorted() }.filterValues { it.isNotEmpty() }
        val report = missing.entries.joinToString("\n") { (v, m) -> "$v: ${m.size} 件（先頭 10 件）\n" + m.take(10).joinToString("\n") }
        withClue("その版の一巡で一度も出ていないもの:\n$report") {
            missing.keys.shouldBeEmpty()
        }
    }

    // ID の無い補助テスト（進捗に数えない）。記録の無い PR の CI でも、「網羅層の区画をすべて回せば XD-11 の期待がそろう」ことを入力の一覧だけで確かめる。
    // 一巡を待っても通らない配線（網羅層に載らないラベルがある）を、毎時の run の前に見つけるため（ADR-158）
    "網羅層（XD-04・06・07）の入力が、XD-11 の期待するラベルをすべて含む" {
        val missing = (expectedCoverageLabels() - exhaustiveLayerLabels()).sorted()
        withClue("網羅層が出さないラベル（${missing.size} 件、先頭 10 件）:\n${missing.take(10).joinToString("\n")}") {
            missing.shouldBeEmpty()
        }
    }
})

class XdCoverageNeedsTest : UnitSpec({
    // ID の無い補助テスト（進捗に数えない）。毎時の xd job が、記録を足したあとに流す（-Pacg.hourly=true、ADR-176）。
    // 版ごとに「窓の中でまだ出ていないラベル」を求め、それを出せる網羅層の区画を .pbt-state/coverage/xd11-needs.json に書く。
    // 次の回（scripts/ci/coverage_cycle.py --next）はその区画を先に回し、「一巡した」の判定（同じ script）は、足りないラベルが無いことを要る。
    // 区画の記録が「そろっている」ことだけを見ると、入力が変わる前の記録（古いコードが作った ID）がラベルを持たないまま「そろった」と数えられ、
    // XD-11 が本番で落ちた（2026-12-09）
    "XD-11 に足りないラベルと、それを出す区画を書く".config(tags = setOf(NamedTag("hourly"))) {
        val versions = kotlinVersions()
        // 判定から XD-11 が数えるまでに時が進んでも窓の端の記録を当てにしないよう、窓を狭めて数える（coverage_cycle.py の --margin-hours と同じ）
        val margin = System.getenv("XD_COVERAGE_MARGIN_HOURS")?.toIntOrNull() ?: 0
        val coverageDir = repoRoot.resolve(".pbt-state/coverage")
        val expected = expectedCoverageLabels()
        val ids = exhaustiveLayerIds()
        val needs =
            versions.associateWith { v ->
                shardsToCover(expected - seenLabels(coverageDir, v, versions.size * 24 - margin), ids)
            }
        coverageDir.mkdirs()
        coverageDir.resolve("xd11-needs.json").writeText(
            needs.entries.joinToString(
                ",",
                prefix = "{",
                postfix = "}\n",
            ) { (v, shards) -> "\"$v\":${shards.joinToString(",", "[", "]")}" },
        )
        needs.forEach { (v, shards) -> println("XD-11 に足りないラベルを出す区画 $v: ${shards.ifEmpty { "なし" }}") }
    }

    "足りないラベルを少ない区画で選び、足りないものが無ければ何も選ばない" {
        // 区画は ID の CRC32 % 24。ID を 3 つ作り、それぞれの区画を求めてから、足りないラベルの組み合わせで貪欲に選ぶ
        val a = "pattern:A processors:X"
        val b = "pattern:B processors:X optionPair:p=1&q=1"
        val c = "pattern:A optionPair:p=1&q=1"
        val ids = listOf(a, b, c)
        shardsToCover(emptySet(), ids) shouldBe emptyList()
        // optionPair を出せるのは b と c。pattern:B まで足りないなら b の区画だけで済む
        val both = shardsToCover(setOf("pattern:B", "optionPair:p=1&q=1"), ids)
        both shouldBe listOf(Shards.of(b))
        // どの ID にも無いラベルは区画を選べない（XD-11 が名指しで落とす）
        shardsToCover(setOf("pattern:NOWHERE"), ids) shouldBe emptyList()
    }
})
