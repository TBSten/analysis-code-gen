package me.tbsten.analysis.code.gen.e2e.xd

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.property.Arb
import io.kotest.property.arbitrary.filter
import io.kotest.property.arbitrary.flatMap
import io.kotest.property.arbitrary.map
import me.tbsten.analysis.code.gen.differential.Aspect
import me.tbsten.analysis.code.gen.differential.ComparisonPolicy
import me.tbsten.analysis.code.gen.differential.DiffInput
import me.tbsten.analysis.code.gen.differential.DiffMilestone
import me.tbsten.analysis.code.gen.differential.DiffResult
import me.tbsten.analysis.code.gen.differential.DiffSource
import me.tbsten.analysis.code.gen.differential.EngineKind
import me.tbsten.analysis.code.gen.differential.EngineRun
import me.tbsten.analysis.code.gen.differential.Expectation
import me.tbsten.analysis.code.gen.e2e.support.CoverageLabels
import me.tbsten.analysis.code.gen.e2e.support.catalog
import me.tbsten.analysis.code.gen.e2e.support.harness
import me.tbsten.analysis.code.gen.e2e.support.needsGradle
import me.tbsten.analysis.code.gen.e2e.support.requiresNative
import me.tbsten.analysis.code.gen.e2e.support.toDiffInput
import me.tbsten.analysis.code.gen.pbt.catalog.CatalogPattern
import me.tbsten.analysis.code.gen.pbt.catalog.UserProject
import me.tbsten.analysis.code.gen.pbt.catalog.composesWith
import me.tbsten.analysis.code.gen.pbt.catalog.fits
import me.tbsten.analysis.code.gen.pbt.catalog.userProject
import me.tbsten.analysis.code.gen.pbt.catalog.userProjectEdgecases
import me.tbsten.analysis.code.gen.pbt.processor.OptionTable
import me.tbsten.analysis.code.gen.pbt.processor.Pairwise
import me.tbsten.analysis.code.gen.pbt.processor.Placement
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorSet
import me.tbsten.analysis.code.gen.pbt.processor.processorSet
import me.tbsten.analysis.code.gen.pbt.run.acgCheckAll
import me.tbsten.analysis.code.gen.pbt.run.acgCheckExhaustive
import me.tbsten.analysis.code.gen.testfoundation.DiffSpec
import me.tbsten.analysis.code.gen.testfoundation.E2ESpec

// 5.29 三者差分テスト（XD）。ハーネスは :differential（ADR-023）、入力はカタログ（ADR-020）と :pbt の Arb（ADR-022）
// XD-01 は ACG-40、XD-03・16・17 は ACG-42 が書いた。XD-05・10 は Native の Provider の型に触れるので :engine-tests、
// XD-09 は XdIncrementalPbtTest、XD-11 は XdCoverageTest
// 比べる強さは ComparisonPolicy.forBridge / forNative（必須の観点を独自に減らさない）

/** XD-06 で、専用のパターンが無いペアに使う背景コードの数。 */
private const val BACKGROUND_ONLY_PROJECTS = 3

/** 単体の Processor と、それに合うパターン（背景コード以外）の組すべて。 */
internal fun singleProcessorInputs(): List<Pair<ProcessorSet, CatalogPattern>> =
    ProcessorId.entries.flatMap { id ->
        val set = ProcessorSet(listOf(id))
        catalog.usable.filter { !it.background && it.fits(set) }.map { set to it }
    }

/**
 * 単体・ペアの網羅層（[singleProcessorInputs]・XD-06）に載らないパターンの入力（ADR-158）。
 * - 背景コード（`PROCESSORS: *`）: どの Processor にも混ぜるので、Processor 1 つずつと組にして単独で流す。
 *   ランダム層（XD-02）は verified の背景コードだけを確率で混ぜるので、candidate の背景コード（Android・テストの SourceSet・expect/actual）は
 *   ここでしか流れない
 * - 3 個以上の Processor を使うパターン（KOI-O-0013）: 単体にもペアにも合わず、ランダム層の組は 2 個までなので、そのパターンの組で流す
 */
internal fun beyondPairsInputs(): List<Pair<ProcessorSet, CatalogPattern>> {
    val backgrounds =
        catalog.usable.filter { it.background }.flatMap { p -> ProcessorId.entries.map { ProcessorSet(listOf(it)) to p } }
    val wide = catalog.usable.filter { !it.background && it.processors.size > 2 }.map { p -> ProcessorSet(p.processors.toList()) to p }
    return backgrounds + wide
}

/**
 * 同じプロセス内の K・B・N だけで流せる入力に絞る。複数 SourceSet・Android のパターンは K を Gradle でしか動かせない（ADR-162）。
 * 同じプロセス内で動かすと、KOI-O-0014（Lazy 注入）のように K がコンパイラごと落ちて、落ち方の stack trace の深さ（`... N more`）が
 * 実行系ごとに違うだけの差が出る（毎時 PBT の XD-06、2026-12-08）。Logger・ラウンド・N は Gradle の入力では測れないので、
 * XD-12〜15 はこれで絞る。そのパターンは XD-04・06・07・08 が Gradle のビルドで比べる。
 */
internal fun <T> List<T>.inProcessOnly(input: (T) -> DiffInput): List<T> = filter { !input(it).needsGradle() }

/** 単体の組（[singleProcessorInputs]）の差分の入力。 */
internal fun singleDiffInput(input: Pair<ProcessorSet, CatalogPattern>): DiffInput = input.second.toDiffInput(input.first)

/** [inProcessOnly] の逆。Gradle のビルドで K と B だけを比べる入力（N は同じプロセス内だけなので動かさない）。 */
internal fun <T> List<T>.gradleOnly(input: (T) -> DiffInput): List<T> = filter { input(it).needsGradle() }

/**
 * XD-18 の入力: KMP に置ける Processor の単体のパターンを commonMain と jvmMain に置く。
 * 複数 SourceSet のパターン（KOI-O-0014 など）は、1 つの SourceSet に畳むと K が同じプロセス内の kct（JVM 1.8）でコンパイラごと落ちて、
 * 落ち方の stack の深さだけが K と B で違う（XD-06 と同じ。毎時 PBT の洗い出しで見つけた。ADR-172）。KMP の配置そのものを持つので、XD-04 が Gradle で比べる
 */
internal fun kmpPlacementInputs(): List<Triple<ProcessorSet, CatalogPattern, Placement>> =
    singleProcessorInputs()
        .filter { (set, _) -> set.order.all { it.kmp } }
        .inProcessOnly(::singleDiffInput)
        .flatMap { (set, p) ->
            listOf(Placement.KMP_COMMON, Placement.KMP_PLATFORM).map { Triple(set.copy(placement = it), p, it) }
        }

/** XD-06 の入力: 30 通りの順序付きペア × そのペアに合うパターン 1 つずつ。専用のパターンが無いペアは背景コード */
internal fun pairInputs(): List<Pair<ProcessorSet, UserProject>> =
    ProcessorSet.singlesAndOrderedPairs().filter { it.order.size == 2 }.flatMap { set ->
        userProjectEdgecases(set, catalog.usable)
            .ifEmpty {
                catalog.usable
                    .filter { it.background }
                    .take(BACKGROUND_ONLY_PROJECTS)
                    .map { UserProject.of(it) }
            }.map { set to it }
    }

/** XD-06 の網羅の記録の ID。 */
internal fun pairCoverageId(
    set: ProcessorSet,
    project: UserProject,
): String = (project.ids.map(CoverageLabels::pattern) + CoverageLabels.processorPair(set)).joinToString(" ")

/** XD-07 の入力: Processor ごとの全オプション値と全ペア（Pairwise の行）× そのオプションに合うパターン 3 つまで。 */
internal fun optionInputs(): List<Triple<ProcessorSet, CatalogPattern, Map<String, String>>> =
    ProcessorId.entries.flatMap { id ->
        val set = ProcessorSet(listOf(id))
        val specs = OptionTable.of(id)
        // kotlin-inject・dagger・room はオプション値が効く専用のパターンを持つ（CB-2、ADR-162）。それでも専用のパターンが見つからない
        // Processor（将来の追加）は、K で通ると分かっている背景コードで回す。値を渡して K / B が一致することだけは見る（ADR-158）
        val patterns =
            catalog.usable.filter { !it.background && it.fits(set) }.take(3).ifEmpty {
                catalog.verified.filter { it.background }.take(BACKGROUND_ONLY_PROJECTS)
            }
        // 全ペアを覆う表（Pairwise）は全値も覆う。値が 1 つのオプションしか無い Processor は既定値の 1 行
        val rows =
            Pairwise.cover(specs.map { it.values.size }).map { row ->
                specs.mapIndexed { i, s -> s.name to s.values[row[i]] }.toMap()
            }
        rows.flatMap { options -> patterns.map { Triple(set, it, options) } }
    }

/** B（と、組に必須の移植版があれば N）で比べ、必須の観点が一致する。比べられなかったら落とす。 */
internal fun DiffResult.shouldMatch(
    set: ProcessorSet,
    requireNative: Boolean = set.requiresNative(),
) {
    withClue(report()) {
        runs.getValue(EngineKind.K).shouldBeInstanceOf<EngineRun.Completed>()
        requireCompared(EngineKind.B)
        if (requireNative) requireCompared(EngineKind.N)
        assertRequiredMatch()
    }
}

class DifferentialE2ETest : E2ESpec({
    case(
        "XD-02",
        "Arb が作った有効な入力は K でビルドが通り、わざと誤った入力は K で想定どおりに失敗する（入力の分類が正しい）",
    ) {
        // ⭐️ ランダム層は同じプロセス内の K で流すので、SourceSet が main だけのパターンを使う。KMP の配置（複数 SourceSet）で verified にしたもの
        // （verifyCatalog が Gradle で確かめた。ADR-167）は、XD-04・XD-07 の Gradle の入力が受け持つ
        val pool = catalog.verified.filter { p -> p.files.all { sourceSetOf(it) == "main" } }
        val inputs =
            Arb
                .processorSet(max = 2)
                // ⭐️ Room は KMP の配置（Gradle のビルド）でだけ動かす（ADR-072・167）。同じプロセス内で Room の jar を読むと PR の Test の既定のヒープ（512m）を
                // 超えて K が OOM になる（PR 202 の CI）。組のペアは XD-06 の網羅層が Room も含めて回す
                .filter { set ->
                    ProcessorId.ROM !in set.order &&
                        pool.any { !it.background && it.composesWith(set) } &&
                        !set.placement.isKmp
                }.flatMap { set -> Arb.userProject(catalog, set, pool).map { set to it } }
        val k = harness()
        acgCheckAll("XD-02 入力の分類が K の結果と合う", inputs, labels = { (set, p) ->
            p.ids.map(CoverageLabels::pattern) +
                CoverageLabels.processorPair(set)
        }) { (set, project) ->
            val input = project.toDiffInput(set)
            val run = k.runEngine(EngineKind.K, input)
            // ⭐️ 落ちたとき K の診断が見えるよう、失敗メッセージに診断を載せる（毎時の失敗の原因が log だけでは分からなかった）
            val diagnostics =
                (run as? EngineRun.Completed)
                    ?.output
                    ?.diagnostics
                    .orEmpty()
                    .joinToString("\n") { "  ${it.severity} ${it.message}" }
            withClue("$project @ $set\nK の診断:\n$diagnostics") {
                run.shouldBeInstanceOf<EngineRun.Completed>()
                when (input.expectation) {
                    Expectation.Valid -> run.output.success shouldBe true
                    Expectation.Invalid -> {
                        run.output.success shouldBe false
                        // わざと誤った入力は、カタログに書いた理由で失敗する（別の理由で落ちて「想定どおり」に見えるのを防ぐ）
                        project.patterns.filter { it.isError && it.expectMessage.isNotBlank() }.forEach { p ->
                            run.output.diagnostics.joinToString("\n") { it.message } shouldContain p.expectMessage
                        }
                    }
                    Expectation.Unknown -> error("カタログの入力は Valid か Invalid のどちらか")
                }
            }
        }
    }
})

class DifferentialXd02RegressionTest : E2ESpec({
    // XD-02 の回帰（毎時の PBT が見つけた。ADR-172）。ほかの Processor と同じ組に入れると、そちらも同じ入力を読んで K が落ちるパターン。
    // KIN-O-0002 は koin と同じ組だと、Koin も javax.inject の @Singleton を読んで abstract な Component で落ちる。
    // DAG-O-0001〜0003 は koin と同じ組だと、Koin が @Inject から定義を作ってコンパイルが落ちる（run 174、seed=8116985607169461111）。
    // CONFLICTS で、ランダム層がその組で選ばないようにしている。Koin が無視するようになってこのテストが落ちたら、そのパターンの CONFLICTS を外す
    listOf(
        "KIN-O-0002" to ProcessorSet(listOf(ProcessorId.KIN, ProcessorId.KOI)),
        "DAG-O-0001" to ProcessorSet(listOf(ProcessorId.DAG, ProcessorId.KOI)),
        "DAG-O-0002" to ProcessorSet(listOf(ProcessorId.KOI, ProcessorId.DAG)),
        "DAG-O-0003" to ProcessorSet(listOf(ProcessorId.DAG, ProcessorId.KOI)),
    ).forEach { (id, set) ->
        "XD-02 の回帰: $id は koin と同じ組では K で通らないので、ランダム層は選ばない" {
            val pattern = catalog.verified.first { it.id == id }
            pattern.conflicts shouldBe setOf(ProcessorId.KOI)
            pattern.fits(set) shouldBe true
            pattern.composesWith(set) shouldBe false
            val run = harness().runEngine(EngineKind.K, pattern.toDiffInput(set))
            run.shouldBeInstanceOf<EngineRun.Completed>().output.success shouldBe false
            val alone = harness().runEngine(EngineKind.K, pattern.toDiffInput(ProcessorSet(set.order.filter { it != ProcessorId.KOI })))
            alone.shouldBeInstanceOf<EngineRun.Completed>().output.success shouldBe true
        }
    }
})

class DifferentialInputRoutingTest : E2ESpec({
    // ADR-172。同じプロセス内の K で流せない入力（複数 SourceSet）は、XD-18 の入力に入れない
    "XD-18 の入力に、複数 SourceSet のパターンは入らず、単一 SourceSet のパターンは入る" {
        val multi = catalog.usable.first { it.id == "KOI-O-0014" }
        singleDiffInput(ProcessorSet(listOf(ProcessorId.KOI)) to multi).needsGradle() shouldBe true
        val ids = kmpPlacementInputs().map { it.second.id }.toSet()
        ids.contains("KOI-O-0014") shouldBe false
        ids.contains("CRM-O-0001") shouldBe true
    }
})

class DifferentialDiffTest : DiffSpec({
    case(
        "XD-04",
        "Processor 単体 × カタログの全パターンで、K と B の生成コード・リソースが正規化後に一致する",
    ) {
        val h = harness(bridge = ComparisonPolicy.forBridge(DiffMilestone.M2), withNative = false, gradle = true)
        // ⭐️ 単体の全パターンに加え、単体・ペアに載らないパターン（背景コード・3 個の Processor）も流す（ADR-158）
        val inputs = singleProcessorInputs() + beyondPairsInputs()
        // ⭐️ 複数 SourceSet・Android の入力は、同じプロセス内では SourceSet が 1 つになってしまうので Gradle で K と B をビルドして比べる（ADR-162）
        val (gradleInputs, inProcessInputs) = inputs.partition { (set, p) -> p.toDiffInput(set).needsGradle() }
        acgCheckExhaustive("XD-04 単体 × 全パターンで K と B が一致", inProcessInputs, id = { (set, p) -> coverageId(set, p) }) { (set, p) ->
            h.run(p.toDiffInput(set)).shouldMatch(set, requireNative = false)
        }
        // 1 件に Gradle のビルドを 2 回（K・B）使うので、PR の標本は 1 件にする。毎時は区画ぶんすべて流す
        acgCheckExhaustive(
            "XD-04 複数 SourceSet・Android を Gradle のビルドで比べて K と B が一致",
            gradleInputs,
            id = { (set, p) -> coverageId(set, p) },
            prSample = 1,
        ) { (set, p) ->
            h.run(p.toDiffInput(set)).shouldMatch(set, requireNative = false)
        }
    }

    case(
        "XD-06",
        "Processor 2 個の全ペア（順番の入れ替えを含む）で、K / B / N の出力が XD-04・XD-05 と同じ基準で一致する",
    ) {
        val h = harness(ComparisonPolicy.forBridge(DiffMilestone.M2), ComparisonPolicy.forNative(DiffMilestone.M2), gradle = true)
        // 30 通りの順序付きペア × そのペアに合うパターン 1 つずつ（userProjectEdgecases）。
        // カタログに専用のパターンが無いペア（kotlin-inject・dagger・room どうし。専用パターンは未収録）は、
        // どの Processor の組にも合う背景コードだけで比べる。ペアを黙って落とさず、30 通りすべてを比べる
        val inputs = pairInputs()
        inputs.map { it.first }.distinct().size shouldBe 30
        val diffInput = { (set, project): Pair<ProcessorSet, UserProject> -> project.toDiffInput(set) }
        acgCheckExhaustive(
            "XD-06 全ペアで K / B / N が一致",
            inputs.inProcessOnly(diffInput),
            id = { (set, p) -> pairCoverageId(set, p) },
        ) { (set, project) ->
            h.run(project.toDiffInput(set)).shouldMatch(set)
        }
        // ⭐️ 複数 SourceSet のパターン（KOI-O-0014 など）を含むペアは Gradle のビルドで K と B を比べる（ADR-162。XD-04・07 と同じ）
        acgCheckExhaustive(
            "XD-06 複数 SourceSet のペアを Gradle のビルドで比べて K と B が一致",
            inputs.gradleOnly(diffInput),
            id = { (set, p) -> pairCoverageId(set, p) },
            prSample = 1,
        ) { (set, project) ->
            h.run(project.toDiffInput(set)).shouldMatch(set, requireNative = false)
        }
    }

    // XD-06 の回帰（毎時の PBT の区画 7 が見つけた）。Koin は「このラウンドで何か作られたか」で KoinMeta を出すかを決める。
    // KSP2 の CodeGenerator は全 Processor で 1 つなので、先に走った cream が作ったファイルでも KoinMeta が出る（Bridge は Processor ごとだった。ADR-125）
    "XD-06 の回帰: cream のあとに koin を動かすと、K と B で KoinMeta の有無が一致する" {
        val h = harness(ComparisonPolicy.forBridge(DiffMilestone.M2), ComparisonPolicy.forNative(DiffMilestone.M2))
        val set = ProcessorSet(listOf(ProcessorId.CRM, ProcessorId.KOI))
        val pattern = catalog.usable.first { it.id == "CRM-R-0030" }
        h.run(pattern.toDiffInput(set)).shouldMatch(set)
    }

    case(
        "XD-07",
        "Processor ごとの全オプション値と、オプション値の全ペアで、K / B / N の出力が一致する",
    ) {
        val h = harness(gradle = true)
        val inputs = optionInputs()
        // ⭐️ 複数 SourceSet・Android のパターン（Room の KMP など）は Gradle のビルドで K と B を比べる。N は同じプロセス内だけなので比べない（ADR-162）
        val (gradleInputs, inProcessInputs) = inputs.partition { (set, p, o) -> p.toDiffInput(set, o).needsGradle() }
        acgCheckExhaustive("XD-07 全オプション値と全ペアで K / B / N が一致", inProcessInputs, id = { (set, p, o) ->
            coverageId(set, p, o)
        }) { (set, p, options) ->
            h.run(p.toDiffInput(set, options)).shouldMatch(set)
        }
        acgCheckExhaustive(
            "XD-07 複数 SourceSet のパターンを Gradle のビルドで比べて K と B が一致",
            gradleInputs,
            id = { (set, p, o) -> coverageId(set, p, o) },
            prSample = 1,
        ) { (set, p, options) ->
            h.run(p.toDiffInput(set, options)).shouldMatch(set, requireNative = false)
        }
    }

    case(
        "XD-08",
        "ビルドの成否とコンパイラ診断（誤った入力を含む）が K / B / N で一致する",
    ) {
        val strict = ComparisonPolicy(required = setOf(Aspect.BuildResult, Aspect.Diagnostics))
        val h = harness(strict, strict, gradle = true)
        // わざと誤った入力をすべて + 有効な入力の網羅層
        val invalid = singleProcessorInputs().filter { (_, p) -> p.isError }
        invalid.shouldNotBeEmptyList()

        // ⭐️ 複数 SourceSet のパターンは K を Gradle でしか動かせないので、Gradle のビルドで K と B の成否・診断を比べる（N は動かさない。ADR-162）
        suspend fun check(
            set: ProcessorSet,
            p: CatalogPattern,
            gradle: Boolean,
        ): DiffResult = h.run(p.toDiffInput(set)).also { it.shouldMatch(set, requireNative = if (gradle) false else set.requiresNative()) }
        acgCheckExhaustive(
            "XD-08 成否と診断が一致（誤った入力）",
            invalid.inProcessOnly(::singleDiffInput),
            id = { (set, p) -> coverageId(set, p) },
        ) { (set, p) ->
            val result = check(set, p, gradle = false)
            // K で本当に失敗している（誤った入力が誤りとして扱われている）
            (result.runs.getValue(EngineKind.K) as EngineRun.Completed).output.success shouldBe false
        }
        acgCheckExhaustive(
            "XD-08 成否と診断が一致（誤った入力・複数 SourceSet を Gradle で）",
            invalid.gradleOnly(::singleDiffInput),
            id = { (set, p) -> coverageId(set, p) },
            prSample = 1,
        ) { (set, p) ->
            val result = check(set, p, gradle = true)
            (result.runs.getValue(EngineKind.K) as EngineRun.Completed).output.success shouldBe false
        }
        val all = singleProcessorInputs()
        acgCheckExhaustive(
            "XD-08 成否と診断が一致（全パターン）",
            all.inProcessOnly(::singleDiffInput),
            id = { (set, p) -> coverageId(set, p) },
        ) { (set, p) ->
            check(set, p, gradle = false)
        }
        acgCheckExhaustive(
            "XD-08 成否と診断が一致（全パターン・複数 SourceSet を Gradle で）",
            all.gradleOnly(::singleDiffInput),
            id = { (set, p) -> coverageId(set, p) },
            prSample = 1,
        ) { (set, p) ->
            check(set, p, gradle = true)
        }
    }

    case(
        "XD-12",
        "K と N の生成コードが正規化後に一致する（段階 2）。差は ADR の許容リストに載ったものだけ",
    ) {
        // 段階 2 の強さ（forNative(M3)）。許容リストは Normalizer の規則として持つ（ADR-023）ので、ここでは足さない
        val h = harness(native = ComparisonPolicy.forNative(DiffMilestone.M3))
        // ⭐️ N は同じプロセス内だけなので、Gradle で流す入力（複数 SourceSet）は XD-04・07・08 に任せる
        val inputs = singleProcessorInputs().filter { (set, _) -> set.requiresNative() }.inProcessOnly(::singleDiffInput)
        acgCheckExhaustive("XD-12 K と N の生成コードが一致（段階 2）", inputs, id = { (set, p) -> coverageId(set, p) }) { (set, p) ->
            val result = h.run(p.toDiffInput(set))
            withClue(result.report()) {
                result.requireCompared(EngineKind.N)
                result.comparison(EngineKind.N).requiredMismatches.shouldBeEmpty()
            }
        }
    }

    case("XD-13", "Logger 出力（レベル・位置・文言）が K と B で一致する") {
        val h = harness(bridge = ComparisonPolicy(required = setOf(Aspect.Logs)), withNative = false)
        acgCheckExhaustive("XD-13 Logger 出力が K と B で一致", singleProcessorInputs().inProcessOnly(::singleDiffInput), id = { (set, p) ->
            coverageId(set, p)
        }) { (set, p) ->
            val result = h.run(p.toDiffInput(set))
            withClue(result.report()) {
                result.requireCompared(EngineKind.B)
                result.comparison(EngineKind.B).requiredMismatches.shouldBeEmpty()
            }
        }
    }

    case(
        "XD-14",
        "Logger 出力のレベルと位置が K と N で一致する（文言は努力目標として計測・表示）",
    ) {
        val h = harness(native = ComparisonPolicy(required = setOf(Aspect.LogLevelsAndLocations), measured = setOf(Aspect.Logs)))
        val inputs = singleProcessorInputs().filter { (set, _) -> set.requiresNative() }.inProcessOnly(::singleDiffInput)
        acgCheckExhaustive("XD-14 Logger のレベルと位置が K と N で一致", inputs, id = { (set, p) -> coverageId(set, p) }) { (set, p) ->
            val result = h.run(p.toDiffInput(set))
            withClue(result.report()) {
                result.requireCompared(EngineKind.N)
                result.comparison(EngineKind.N).requiredMismatches.shouldBeEmpty()
            }
        }
    }

    case("XD-15", "ラウンド数と各ラウンドの生成ファイルが K と B で一致する") {
        val h = harness(bridge = ComparisonPolicy(required = setOf(Aspect.Rounds)), withNative = false)
        acgCheckExhaustive("XD-15 ラウンドが K と B で一致", singleProcessorInputs().inProcessOnly(::singleDiffInput), id = { (set, p) ->
            coverageId(set, p)
        }) { (set, p) ->
            val result = h.run(p.toDiffInput(set))
            withClue(result.report()) {
                result.requireCompared(EngineKind.B)
                // ラウンドを測れない実行系だと比較が黙って飛ぶので、両方が測れていることを先に確かめる
                result.normalized
                    .getValue(EngineKind.K)
                    .rounds
                    .shouldNotBeNull()
                result.normalized
                    .getValue(EngineKind.B)
                    .rounds
                    .shouldNotBeNull()
                result.comparison(EngineKind.B).requiredMismatches.shouldBeEmpty()
            }
        }
    }

    case(
        "XD-18",
        "KMP の配置（commonMain / プラットフォーム）を入力の次元に加えても、K（Compatible モード）と B の出力が一致する",
    ) {
        // KMP に置ける Processor のパターンを commonMain と jvmMain に置く。K は Gradle フィクスチャのランナーで動かす（ADR-023）
        val h = harness(bridge = ComparisonPolicy.forBridge(DiffMilestone.M3), withNative = false)
        val inputs = kmpPlacementInputs()
        acgCheckExhaustive("XD-18 KMP の配置で K と B が一致", inputs, id = { (set, p, _) ->
            coverageId(set, p) + " placement:${set.placement}"
        }) { (set, p, placement) ->
            val base = p.toDiffInput(set)
            val sourceSet = if (placement == Placement.KMP_COMMON) "commonMain" else "jvmMain"
            val input: DiffInput = base.copy(sources = base.sources.map { DiffSource(it.path, it.content, sourceSet) })
            h.run(input).shouldMatch(set, requireNative = false)
        }
    }
})

/**
 * 網羅層の 1 件の ID。空白区切りで網羅のラベル（CoverageLabels）を並べる。acgCheckExhaustive はこの ID を網羅の記録に書くので、
 * XD-11 が空白で分けて「パターン・オプション値・オプション値の組・Processor のペア」を数えられる
 */
internal fun coverageId(
    set: ProcessorSet,
    p: CatalogPattern,
    options: Map<String, String> = emptyMap(),
): String {
    val opts = options.entries.map { it.key to it.value }
    val pairs = opts.flatMapIndexed { i, a -> opts.drop(i + 1).map { b -> CoverageLabels.optionPair(a, b) } }
    return (
        listOf(CoverageLabels.pattern(p.id), CoverageLabels.processorPair(set)) +
            opts.map { CoverageLabels.option(it.first, it.second) } +
            pairs
    ).joinToString(" ")
}

private fun <T> List<T>.shouldNotBeEmptyList() = withClue("入力が空") { isEmpty() shouldBe false }
