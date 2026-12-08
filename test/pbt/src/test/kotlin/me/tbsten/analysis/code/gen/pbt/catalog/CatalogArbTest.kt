package me.tbsten.analysis.code.gen.pbt.catalog

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.RandomSource
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorSet
import me.tbsten.analysis.code.gen.pbt.run.Shards
import me.tbsten.analysis.code.gen.testfoundation.UnitSpec
import java.io.File

/** リポジトリのカタログ（ACG-41）があればそれを、無ければテスト用の小さなカタログを使う。 */
private fun catalogs(): List<PatternCatalog> {
    val fixture = File(CatalogArbTest::class.java.getResource("/catalog-fixture/index.json")!!.toURI())
    return listOfNotNull(PatternCatalog.loadOrNull(fixture), PatternCatalog.loadOrNull())
}

private fun setFor(p: CatalogPattern): ProcessorSet = ProcessorSet(p.processors.sortedBy { it.ordinal })

private fun pattern(
    id: String,
    options: List<Map<String, String>> = emptyList(),
    processors: Set<ProcessorId> = setOf(ProcessorId.entries.first()),
    conflicts: Set<ProcessorId> = emptySet(),
) = CatalogPattern(
    id = id,
    title = id,
    owner = "cream",
    source = "T",
    processors = processors,
    background = false,
    expect = Expect.OK,
    expectMessage = "",
    options = options,
    tags = emptySet(),
    status = PatternStatus.VERIFIED,
    shard = -1,
    path = "$id.kt",
    files = listOf("$id.kt"),
    conflicts = conflicts,
)

class CatalogArbTest : UnitSpec({
    case("XD-01", "入力パターンカタログの全パターンが Arb から生成されうる（カタログと Arb がずれていない）") {
        for (catalog in catalogs()) {
            withClue("カタログ ${catalog.baseDir}（${catalog.patterns.size} 件）") {
                val usable = catalog.usable

                // 1. 決定的な網羅層: 24 区画を合わせると、使えるパターンがちょうど 1 回ずつ出る
                val fromShards = (0 until catalog.shards).flatMap { s -> catalog.shard(s).flatMap { it.ids } }
                fromShards shouldContainExactlyInAnyOrder usable.map { it.id }

                // 2. index.json の区画は ID の CRC32 % 24 と一致する（Kotlin 側と catalog.py 側の式がずれていない）
                usable
                    .filter { it.shard >= 0 }
                    .filter { it.shard != Shards.of(it.id, catalog.shards) }
                    .map { it.id }
                    .shouldBeEmpty()

                // 3. ランダム層: 背景でないパターンは、自分の Processor の組の Arb の edgecase に必ず入る
                val unknown = usable.filter { !it.background && it.processors.isEmpty() }
                withClue("Processor が分からないパターン") { unknown.map { it.id }.shouldBeEmpty() }
                for (p in usable.filter { !it.background }) {
                    userProjectEdgecases(setFor(p), usable).map { it.ids }.contains(listOf(p.id)) shouldBe true
                }

                // 4. 背景コードは、どの組の Arb でも選ばれうる（十分な回数引くと全部出る）
                val bgs = usable.filter { it.background }.map { it.id }.toSet()
                val anySet = setFor(usable.first { !it.background })
                val arb = Arb.userProject(catalog, anySet, usable)
                val rs = RandomSource.seeded(1L)
                val drawn = HashSet<String>()
                repeat(200 * (bgs.size + 1)) {
                    val up = arb.sample(rs).value
                    drawn += up.background.map { it.id }
                    // 組み立て規則: 主は組に合う・エラーは 1 個まで・同じファイルパスは無い
                    up.primary.all { it.fits(anySet) } shouldBe true
                    up.patterns.count { it.isError } shouldBeLessThanOrEqual 1
                    up.patterns.flatMap { it.files }.let { it.size shouldBe it.toSet().size }
                }
                drawn shouldBe bgs

                // 5. index.json の files と、パターン本体の FILE 区切りが一致する
                for (p in usable) {
                    withClue(p.id) { catalog.sources(p).keys.toList() shouldBe p.files }
                }
            }
        }
    }

    "rejected は使わず、ランダム層の既定は verified だけ" {
        val catalog = catalogs().first()
        catalog.usable.none { it.status == PatternStatus.REJECTED } shouldBe true
        catalog.verified.all { it.status == PatternStatus.VERIFIED } shouldBe true
        val arb = Arb.userProject(catalog, ProcessorSet(listOf(ProcessorId.KOI, ProcessorId.CRM)))
        val rs = RandomSource.seeded(2L)
        repeat(100) {
            arb
                .sample(rs)
                .value.patterns
                .all { it.status == PatternStatus.VERIFIED } shouldBe true
        }
    }

    "options はオブジェクトの配列として読む" {
        val catalog = catalogs().first()
        catalog.patterns.first { it.id == "KOI-O-0001" }.options shouldBe listOf(mapOf("KOIN_CONFIG_CHECK" to "true"))
    }

    "縮小はパターン単位で、主は 1 個まで残す" {
        val catalog = catalogs().first()
        val all = catalog.usable
        val up = UserProject(all.filter { !it.background }.take(2), all.filter { it.background })
        UserProjectShrinker.shrink(up).all { it.primary.isNotEmpty() } shouldBe true
    }

    // ADR-073: 組み立てで、宣言するパッケージがぶつかるもの・OPTIONS の組が違うものは混ぜない（XD-02 の反例 CRM-T-0089 + CRM-T-0338）
    "compose は宣言するパッケージがぶつかるパターンを落とす" {
        val a = pattern("A")
        val b = pattern("B")
        val c = pattern("C")
        val packages = mapOf("A" to setOf("x.gen"), "B" to setOf("x.gen"), "C" to setOf("y"))
        UserProject.compose(listOf(a, b, c), emptyList()) { packages.getValue(it.id) }.ids shouldBe listOf("A", "C")
    }

    "compose は OPTIONS の組が違うパターンを落とし、同じ組か組の無いものは混ぜる" {
        val a = pattern("A", options = listOf(mapOf("k" to "1")))
        val b = pattern("B", options = listOf(mapOf("k" to "2")))
        val c = pattern("C", options = listOf(mapOf("k" to "1")))
        val d = pattern("D")
        val project = UserProject.compose(listOf(d, a, b, c), emptyList())
        project.ids shouldBe listOf("D", "A", "C")
        project.preferredOptions shouldBe mapOf("k" to "1")
    }

    // ADR-130: OPTIONS の無い主のパターン（既定のオプションで書いてある）に、別のパターンの OPTIONS を当てない（XD-02 の反例 CRM-O-0004 + CRM-T-0249）
    "compose（strictOptions）は主のパターンで OPTIONS の有無を混ぜず、背景コードは混ぜる" {
        val own = pattern("OWN")
        val withOptions = pattern("OPT", options = listOf(mapOf("k" to "1")))
        val background = pattern("BG")
        UserProject.compose(listOf(own, withOptions), listOf(background), strictOptions = true).ids shouldBe listOf("OWN", "BG")
        UserProject.compose(listOf(withOptions, own), listOf(background), strictOptions = true).ids shouldBe listOf("OPT", "BG")
    }

    // ADR-172: CONFLICTS に挙げた Processor が組に居るとき、ランダム層（K が通ると期待する入力）はそのパターンを使わない（毎時 PBT の XD-02 の反例 KIN-O-0002 @ KIN+KOI）
    "ランダム層は CONFLICTS の Processor と同じ組ではそのパターンを選ばず、網羅層の fits は変えない" {
        val plain = pattern("PLAIN", processors = setOf(ProcessorId.KIN))
        val conflicting = pattern("CONF", processors = setOf(ProcessorId.KIN), conflicts = setOf(ProcessorId.KOI))
        val catalog = PatternCatalog(listOf(plain, conflicting), shards = 24, baseDir = null)
        val kinKoi = ProcessorSet(listOf(ProcessorId.KIN, ProcessorId.KOI))
        conflicting.fits(kinKoi) shouldBe true
        conflicting.composesWith(kinKoi) shouldBe false
        conflicting.composesWith(ProcessorSet(listOf(ProcessorId.KIN))) shouldBe true
        val rs = RandomSource.seeded(3L)
        val arb = Arb.userProject(catalog, kinKoi, catalog.verified)
        repeat(200) {
            arb
                .sample(rs)
                .value.ids
                .contains("CONF") shouldBe false
        }
        // 網羅層の edgecase（XD-06 の入力）は fits のまま
        userProjectEdgecases(kinKoi, catalog.verified).map { it.ids } shouldContainExactlyInAnyOrder listOf(listOf("PLAIN"), listOf("CONF"))
    }
})
