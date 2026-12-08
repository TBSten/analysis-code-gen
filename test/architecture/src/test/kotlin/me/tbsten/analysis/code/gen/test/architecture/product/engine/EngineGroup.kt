@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.product.engine

import me.tbsten.analysis.code.gen.test.architecture.INTELLIJ
import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLINX_SERIALIZATION
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_COMPILER
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.product.engine.analysis.analysisGroup
import me.tbsten.analysis.code.gen.test.architecture.product.engine.bridge.bridgeGroup
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.engineGroup() = "Engine".group {
    summary = "公開 API の裏で動く内部モジュール（@InternalAnalysisCodegenApi）"

    "ProjectModel".role {
        summary = "Gradle・AA に依存しないプロジェクトモデル。JSON で直列化でき、CLI の入力にもなる"
        layout { mainKotlin("modules/analysis-code-gen-project-model", "model") / "*".ktFile() }
        "Gradle にも AA にも依存しない".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(KOTLINX_SERIALIZATION)
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("me.tbsten.analysis.code.gen.model.**")
            allow(anythingElse)
        }
    }
    "EngineSpi".role {
        summary = "Bridge などが処理エンジンへ参加するための SPI（ADR-017）"
        layout { mainKotlin("modules/analysis-code-gen-engine-spi", "engine/spi") / "*".ktFile() }
        "processor-api と project-model の上に載る".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLIN_COMPILER)
            `import`(INTELLIJ)
            `import`("me.tbsten.analysis.code.gen.processor.**")
            `import`("me.tbsten.analysis.code.gen.model.**")
            `import`("me.tbsten.analysis.code.gen.engine.spi.**")
            allow(anythingElse)
        }
    }
    analysisGroup()
    "IncrementalEngine".role {
        summary = "依存グラフ・入力スナップショット・dirty 計算（ADR-015）"
        layout { mainKotlin("modules/analysis-code-gen-incremental-engine", "incremental") / "*".ktFile() }
        "AA に依存しない（Reference Engine や単体テストで AA なしに回すため）".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLINX_SERIALIZATION)
            `import`("me.tbsten.analysis.code.gen.processor.**")
            `import`("me.tbsten.analysis.code.gen.model.**")
            `import`("me.tbsten.analysis.code.gen.incremental.**")
            allow(anythingElse)
        }
    }
    "ProcessingEngine".role {
        summary = "ラウンド制御・Processor の読み込み・出力トランザクション（ADR-014）。エンジンの組み立てはここ 1 か所"
        // サブパッケージ engine.spi は engine-spi モジュールなので、ここはパッケージの直下だけ
        layout { mainKotlin("modules/analysis-code-gen-processing-engine", "engine") / "*".ktFile() }
        "エンジンの各部を組み立てる".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            // Gradle の Worker からの入口 EngineEntryPoint（JDK の型と ProjectModel の JSON だけで受ける。ADR-063）
            `import`(KOTLINX_SERIALIZATION)
            `import`(KOTLIN_COMPILER)
            `import`(INTELLIJ)
            `import`("me.tbsten.analysis.code.gen.**")
            not.`import`("me.tbsten.analysis.code.gen.ksp.**")
            allow(anythingElse)
        }
    }
    bridgeGroup()
    "Cli".role {
        summary = "Gradle に依存しない実行。project-model の JSON を受けて生成する（ADR-040）"
        layout { mainKotlin("modules/analysis-code-gen-cli", "cli") / "{Main,Cli*}".ktFile() }
        "Gradle に依存しない".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLINX_SERIALIZATION)
            `import`("me.tbsten.analysis.code.gen.**")
            not.`import`("me.tbsten.analysis.code.gen.gradle.**")
            allow(anythingElse)
        }
    }
}
