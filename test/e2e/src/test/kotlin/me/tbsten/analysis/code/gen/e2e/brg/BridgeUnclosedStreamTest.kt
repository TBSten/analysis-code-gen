package me.tbsten.analysis.code.gen.e2e.brg

import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import me.tbsten.analysis.code.gen.testing.TestEngine
import me.tbsten.analysis.code.gen.testing.runCodegenTest

// ケース ID の無い補助テスト（ADR-100）。KSP2 は書いた内容を FileOutputStream へ直接出すので、Processor が stream を閉じなくても生成物が残る。
// Koin Annotations の `@KoinApplication` の生成が閉じない（RW-KOI-B3）。Bridge も同じ結果にし、K と B で同じテストが通る

private fun unclosedOutputIsKept(engine: TestEngine) {
    val provider =
        SymbolProcessorProvider { env ->
            object : SymbolProcessor {
                private var done = false

                override fun process(resolver: Resolver): List<KSAnnotated> {
                    if (done) return emptyList()
                    done = true
                    // 閉じない（use も close もしない）
                    env.codeGenerator
                        .createNewFile(Dependencies(false), "com.example", "Unclosed")
                        .write("package com.example\n\nval unclosed = true".toByteArray())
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
    result.generatedFile("Unclosed.kt") shouldContain "val unclosed = true"
}

class BridgeUnclosedStreamTest : IntegrationSpec({
    "KSP2 は閉じなかった stream の内容も生成物に残す" { unclosedOutputIsKept(TestEngine.Ksp2) }
    "Bridge も閉じなかった stream の内容を生成物に残す" { unclosedOutputIsKept(TestEngine.AnalysisCodegen) }
})
