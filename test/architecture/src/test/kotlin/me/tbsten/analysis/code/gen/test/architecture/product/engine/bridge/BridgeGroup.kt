@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.product.engine.bridge

import me.tbsten.analysis.code.gen.test.architecture.INTELLIJ
import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLINX_SERIALIZATION
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_COMPILER
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.portedFromHeader
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.bridgeGroup() = "Bridge".group {
    summary = "KSP の Processor をエンジンで動かす Bridge（ADR-017、ADR-062）。Adapter・KSP2 から写した実装・ServiceLoader への登録"

    "KspBridge".role {
        summary = "KSP の Processor をエンジンのラウンドで回す Adapter（Frontend・CodeGenerator・Logger の橋渡し、ADR-017、ADR-062）"
        layout { mainKotlin("modules/analysis-code-gen-ksp-bridge", "ksp/bridge") / "{Ksp,Bridge}*".ktFile() }
        "エンジンとは engine-spi だけでやり取りする（ADR-012）".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("com.google.devtools.ksp.**")
            `import`(KOTLIN_COMPILER)
            `import`(INTELLIJ)
            `import`("me.tbsten.analysis.code.gen.processor.**")
            `import`("me.tbsten.analysis.code.gen.engine.spi.**")
            `import`("me.tbsten.analysis.code.gen.ksp.**")
            allow(anythingElse)
        }
    }
    "KspBridgePorted".role {
        summary = "KSP2 から写した KSP API の AA 実装（Resolver・KS*・増分の土台、ADR-018、ADR-062）。上流との差分を小さく保つ"
        documented = false
        layout {
            mainKotlin("modules/analysis-code-gen-ksp-bridge", "ksp/bridge") / "{common,impl}" / "**" / "*".ktFile()
            mainKotlin("modules/analysis-code-gen-ksp-bridge", "ksp/bridge") / "InternalKSPException".ktFile()
        }
        portedFromHeader()
        "エンジンとは engine-spi だけでやり取りする（ADR-012）。上流の書き方（JDK・kotlinx.serialization）はそのまま".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            fileAnnotation("Suppress")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLINX_SERIALIZATION)
            `import`("com.google.devtools.ksp.**")
            `import`(KOTLIN_COMPILER)
            `import`(INTELLIJ)
            `import`("org.jetbrains.org.objectweb.asm.**")
            `import`("me.tbsten.analysis.code.gen.ksp.bridge.**")
            // Hybrid API: KS 実装クラスが HybridAnalysisAccess を実装する（ADR-017、ADR-076）
            `import`("me.tbsten.analysis.code.gen.ksp.hybrid.HybridAnalysisAccess")
            allow(anythingElse)
        }
    }
    "KspBridgeServiceRegistration".role {
        summary = "KSP の Frontend をエンジンの ServiceLoader に登録するファイル（ADR-017）"
        documented = false
        layout {
            "modules/analysis-code-gen-ksp-bridge/src/main/resources/META-INF/services" /
                "me.tbsten.analysis.code.gen.engine.spi.ProcessorFrontend".file()
        }
    }
}
