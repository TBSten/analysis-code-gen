package me.tbsten.analysis.code.gen.e2e.bkmp

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import me.tbsten.analysis.code.gen.e2e.brg.inspectBoth
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec

// ADR-109: KSP2 は JVM ターゲットの Compilation を、commonMain と jvmMain を合わせた 1 つの JVM モジュールとして解析する。
// Bridge も、commonMain だけにソースがあるときに同じものを Processor に見せる（XD-18 が commonMain 配置で K と B を比べる）。
// ケース ID の無い補助テスト（進捗には数えない）
class BridgeCommonMainJvmViewTest : IntegrationSpec({
    "commonMain のソースでも、JDK の型を解決でき、Processor が受け取るプラットフォームも KSP2 と同じ JVM になる" {
        val pair =
            inspectBoth(
                sources = {
                    sourceSet("commonMain") {
                        kotlin("a/A.kt", "package a\nimport java.time.Instant\nclass A(val at: Instant)")
                    }
                },
                dump = { resolver, environment ->
                    val instant = resolver.getClassDeclarationByName(resolver.getKSNameFromString("java.time.Instant"))
                    val a = resolver.getClassDeclarationByName(resolver.getKSNameFromString("a.A"))!!
                    "instant=${instant != null}\n" +
                        "propertyType=${a.getAllProperties().single().type.resolve().declaration.qualifiedName?.asString()}\n" +
                        "platforms=${environment.platforms.map { it.platformName }}"
                },
            )
        pair.ksp2 shouldContain "instant=true"
        pair.ksp2 shouldContain "propertyType=java.time.Instant"
        pair.bridge shouldBe pair.ksp2
    }
})
