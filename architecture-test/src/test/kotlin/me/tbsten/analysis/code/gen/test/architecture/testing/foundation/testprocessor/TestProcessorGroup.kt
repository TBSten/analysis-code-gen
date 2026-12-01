@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing.foundation.testprocessor

import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.testProcessorGroup() = "TestProcessor".group {
    summary = "テスト用 Processor TP-*。core が生成内容を決め、ksp と native が同じ生成物を出すように包む（ADR-027）"

    "TestProcessorCore".role {
        summary = "TP-* の生成内容・名前・オプション・観察イベント"
        layout { mainKotlin("test-processors/core", "testprocessors") / "{Tp*,Probe*}".ktFile() }
        "KSP にも AA にも依存しない（ksp と native の両方から使うため）".ktFileContent {
            `package`(matchingDirectory)
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("me.tbsten.analysis.code.gen.testprocessors.**")
            allow(anythingElse)
        }
    }
    "TestProcessorKsp".role {
        summary = "TP-* を KSP の SymbolProcessor として包んだもの"
        layout { mainKotlin("test-processors/ksp", "testprocessors/ksp") / "{TpKsp*,KspSupport}".ktFile() }
    }
    "TestProcessorNative".role {
        summary = "TP-* を Native Processor として包んだもの"
        layout { mainKotlin("test-processors/native", "testprocessors/native") / "{TpNative*,NativeSupport}".ktFile() }
    }
    "TestProcessorServiceRegistration".role {
        summary = "ksp 版・native 版の Processor を ServiceLoader に登録するファイル"
        documented = false
        layout {
            "test-processors/ksp/src/main/resources/META-INF/services" / "com.google.devtools.ksp.processing.SymbolProcessorProvider".file()
            "test-processors/native/src/main/resources/META-INF/services" /
                "me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider".file()
        }
    }
    "TestProcessorReadme".role {
        summary = "TP-* の一覧と使い方"
        documented = false
        layout { "test-processors" / "README.md".file() }
    }
}
