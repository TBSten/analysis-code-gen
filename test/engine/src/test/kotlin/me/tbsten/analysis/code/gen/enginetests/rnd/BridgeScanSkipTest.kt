package me.tbsten.analysis.code.gen.enginetests.rnd

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import me.tbsten.analysis.code.gen.testing.TestEngine
import me.tbsten.analysis.code.gen.testing.runCodegenTest

// ADR-145: ラウンドの注釈の走査で、`@` の書かれていないファイルを飛ばし、KSFile を使うまで作らない。
// 飛ばしても、注釈付きの宣言を取りこぼさない（KSP2 と同じ結果になる）ことを、書き方の違うファイルで確かめる

/** 1 ラウンドの観察: `getSymbolsWithAnnotation("scan.Mark")` の結果と、`getNewFiles`・`getAllFiles` のファイル名。 */
private data class Observation(
    val round: Int,
    val marked: List<String>,
    val newFiles: Set<String>,
    val allFiles: Set<String>,
)

/** ラウンド 1 で、注釈付きと注釈無しのファイルを 1 つずつ生成する。ラウンド 2 以降は何も作らない。 */
private class ScanProvider : SymbolProcessorProvider {
    val observations = mutableListOf<Observation>()

    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        object : SymbolProcessor {
            private var round = 0

            override fun process(resolver: Resolver): List<KSAnnotated> {
                round++
                observations +=
                    Observation(
                        round = round,
                        marked =
                            resolver
                                .getSymbolsWithAnnotation("scan.Mark")
                                .map(::describe)
                                .sorted()
                                .toList(),
                        newFiles = resolver.getNewFiles().map(KSFile::fileName).toSet(),
                        allFiles = resolver.getAllFiles().map(KSFile::fileName).toSet(),
                    )
                if (round == 1) {
                    environment.codeGenerator
                        .createNewFile(Dependencies(false), "scan", "GenMarked")
                        .use { it.write("package scan\n\n@Mark\nclass GenMarked\n".toByteArray()) }
                    environment.codeGenerator
                        .createNewFile(Dependencies(false), "scan", "GenPlain")
                        .use { it.write("package scan\n\nclass GenPlain\n".toByteArray()) }
                }
                return emptyList()
            }
        }

    private fun describe(annotated: KSAnnotated): String =
        when (annotated) {
            is KSFile -> "file:${annotated.fileName}"
            is KSDeclaration -> annotated.qualifiedName?.asString() ?: annotated.simpleName.asString()
            else -> annotated.toString()
        }
}

/** ラウンド 1 で KSFile を持ち、ラウンド 2 でそれを Dependencies に使う（走査を飛ばされたファイルでも、前のラウンドの KSFile が使えること）。 */
private class CarryOverFileProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        object : SymbolProcessor {
            private var round = 0
            private var carried: KSFile? = null

            override fun process(resolver: Resolver): List<KSAnnotated> {
                round++
                if (round == 1) {
                    carried = resolver.getAllFiles().first { it.fileName == "Plain.kt" }
                    environment.codeGenerator.createNewFile(Dependencies(false), "scan", "Round1").use {
                        it.write("package scan\n\nclass Round1\n".toByteArray())
                    }
                } else if (round == 2) {
                    environment.codeGenerator
                        .createNewFile(Dependencies(false, checkNotNull(carried)), "scan", "Round2")
                        .use { it.write("package scan\n\nclass Round2\n".toByteArray()) }
                }
                return emptyList()
            }
        }
}

private fun runScan(engine: TestEngine): List<Observation> {
    val provider = ScanProvider()
    val result =
        runCodegenTest(engine) {
            // 注釈の定義（ファイルにも付けられる）と、注釈も `@` も無いファイル（走査を飛ばされる）
            kotlin(
                "scan/Mark.kt",
                "package scan\n\n@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.FILE)\nannotation class Mark",
            )
            kotlin("scan/Plain.kt", "package scan\n\nclass Plain(val name: String)")
            // 注釈付き
            kotlin("scan/Marked.kt", "package scan\n\n@Mark\nclass Marked")
            // `@` はあるが注釈ではない（コメント・文字列・ラベル）。走査するが、何も見つからない
            kotlin(
                "scan/AtOnly.kt",
                "package scan\n\n// @Mark はコメント\nclass AtOnly {\n    val s = \"@Mark\"\n    fun f() = listOf(1).forEach { return@forEach }\n}",
            )
            // ファイルの注釈
            kotlin("scan/FileAnn.kt", "@file:Mark\n\npackage scan\n\nclass InFile")
            // typealias 越しの注釈（`scan.Mark` に展開される）
            kotlin("scan/Alias.kt", "package scan\n\ntypealias M = Mark")
            kotlin("scan/ViaAlias.kt", "package scan\n\n@M\nclass ViaAlias")
            // メンバー・引数の注釈
            kotlin("scan/Members.kt", "package scan\n\nclass Members {\n    @Mark\n    fun marked(@Mark p: Int) = p\n}")
            ksp(provider)
        }
    withClue("$engine の診断:\n${result.messages}") { result.isSuccess shouldBe true }
    return provider.observations
}

class BridgeScanSkipTest : IntegrationSpec({
    "注釈の走査は、`@` の書き方の違うファイルでも KSP2 と同じ結果になる（ADR-145）" {
        val k = runScan(TestEngine.Ksp2)
        val b = runScan(TestEngine.AnalysisCodegen)

        // ラウンド 1 は元のファイルだけ、ラウンド 2 は生成した 2 つだけが新しいファイル
        b.map { it.round } shouldBe listOf(1, 2)
        b.map { it.marked } shouldBe k.map { it.marked }
        val round1 = b[0].marked
        listOf("scan.Marked", "scan.ViaAlias", "scan.Members.marked", "file:FileAnn.kt").forEach { round1 shouldContain it }
        round1 shouldNotContain "scan.Plain"
        round1 shouldNotContain "scan.AtOnly"
        // ラウンド 2: 生成した注釈付きのクラスだけ。元のファイルのものは出ない
        b[1].marked shouldBe listOf("scan.GenMarked")
    }

    "KSFile を使うまで作らなくても、getNewFiles・getAllFiles は KSP2 と同じファイルを返す（ADR-145）" {
        val k = runScan(TestEngine.Ksp2)
        val b = runScan(TestEngine.AnalysisCodegen)
        b.map { it.newFiles } shouldBe k.map { it.newFiles }
        b.map { it.allFiles } shouldBe k.map { it.allFiles }
        // 注釈の無い生成物（GenPlain）も、ラウンド 2 の新しいファイルに入る（走査を飛ばすだけで、一覧からは外さない）
        b[1].newFiles shouldBe setOf("GenMarked.kt", "GenPlain.kt")
        b[1].allFiles shouldContain "Plain.kt"
    }

    "ラウンド 1 の KSFile（走査を飛ばしたファイル）を、ラウンド 2 の Dependencies に使っても例外にならない（ADR-145）" {
        listOf(TestEngine.Ksp2, TestEngine.AnalysisCodegen).forEach { engine ->
            val result =
                runCodegenTest(engine) {
                    kotlin("scan/Plain.kt", "package scan\n\nclass Plain(val name: String)")
                    ksp(CarryOverFileProvider())
                }
            withClue("$engine の診断:\n${result.messages}") { result.isSuccess shouldBe true }
            result.generatedFiles.keys.any { it.endsWith("Round2.kt") } shouldBe true
        }
    }
})
