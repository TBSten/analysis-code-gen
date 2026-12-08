@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.product.engine.analysis

import me.tbsten.analysis.code.gen.test.architecture.INTELLIJ
import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_COMPILER
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.analysisGroup() = "Analysis".group {
    summary = "AA Standalone の環境構築と、その環境が前提とするクラスの代替（ADR-011、ADR-060）"

    "AnalysisEngine".role {
        summary = "AA Standalone の環境構築・Module Graph・無効化（ADR-011）"
        layout { mainKotlin("modules/analysis-code-gen-analysis-engine", "analysis") / "*".ktFile() }
        "ラウンド制御（processing-engine）を知らない".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            // KSP2 から写した環境構築は AA の internal を使う（INVISIBLE_REFERENCE の抑止。ADR-060）
            fileAnnotation("Suppress")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLIN_COMPILER)
            `import`(INTELLIJ)
            `import`("me.tbsten.analysis.code.gen.processor.**")
            `import`("me.tbsten.analysis.code.gen.model.**")
            `import`("me.tbsten.analysis.code.gen.analysis.**")
            allow(anythingElse)
        }
    }
    "AnalysisEngineCoroutinesShim".role {
        summary = "IntelliJ Platform が JetBrains 版 kotlinx-coroutines にだけある前提で呼ぶクラスの代替（ADR-060）"
        layout { "modules/analysis-code-gen-analysis-engine/src/main/kotlin/kotlinx/coroutines/internal/intellij" / "IntellijCoroutines".ktFile() }
    }
}
