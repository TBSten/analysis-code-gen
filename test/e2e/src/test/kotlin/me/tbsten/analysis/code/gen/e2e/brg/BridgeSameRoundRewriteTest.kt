package me.tbsten.analysis.code.gen.e2e.brg

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import io.kotest.matchers.shouldBe
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import me.tbsten.analysis.code.gen.testing.TestEngine
import me.tbsten.analysis.code.gen.testing.runCodegenTest

// ADR-108: 同じラウンドで同じパスを作り直すと、KSP2 は FileAlreadyExistsException.file（実在するファイル）へ直接書き直した内容が残る
// （Koin Annotations の expect / actual のモジュールが同じ出力先を 3 回作る）。Bridge も最後に書いた内容を出力にする
// ケース ID の無い補助テスト（進捗には数えない）
private fun rewriteSameRound(engine: TestEngine): String {
    val provider =
        SymbolProcessorProvider { env ->
            object : SymbolProcessor {
                private var done = false

                override fun process(resolver: Resolver): List<KSAnnotated> {
                    if (done) return emptyList()
                    done = true
                    listOf("first", "second", "third").forEach { body ->
                        val content = "package com.example\n\nval value = \"$body\"\n"
                        try {
                            env.codeGenerator
                                .createNewFile(
                                    Dependencies(false),
                                    "com.example",
                                    "Same",
                                ).use { it.write(content.toByteArray()) }
                        } catch (e: FileAlreadyExistsException) {
                            e.file.writeText(content)
                        }
                    }
                    return emptyList()
                }
            }
        }
    val result =
        runCodegenTest(engine) {
            kotlin("com/example/A.kt", "package com.example\n\nclass A")
            ksp(provider)
        }
    result.isSuccess shouldBe true
    return result.generatedFile("Same.kt")
}

class BridgeSameRoundRewriteTest : IntegrationSpec({
    "同じラウンドで同じパスを作り直し、例外の file へ直接書き直した内容が、KSP2 と同じく最終の出力になる" {
        val ksp2 = rewriteSameRound(TestEngine.Ksp2)
        ksp2 shouldBe "package com.example\n\nval value = \"third\"\n"
        rewriteSameRound(TestEngine.AnalysisCodegen) shouldBe ksp2
    }
})
