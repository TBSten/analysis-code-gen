@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.product.publicapi

import me.tbsten.analysis.code.gen.test.architecture.INTELLIJ
import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLINX_SERIALIZATION
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_COMPILER
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.publicApiGroup() = "PublicApi".group {
    summary = "利用者が直接使う公開モジュール（BCV の対象）"

    "ProcessorApi".role {
        summary = "Native Processor 向けの公開 API（ADR-013）。AA の型を compileOnlyApi で見せる"
        layout { mainKotlin("modules/analysis-code-gen-processor-api", "processor") / "*".ktFile() }
        "AA と自分のパッケージだけを使う".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLIN_COMPILER)
            `import`(INTELLIJ)
            `import`("me.tbsten.analysis.code.gen.processor.**")
            allow(anythingElse)
        }
    }
    "GradlePlugin".role {
        summary = "KGP / AGP と統合する Gradle plugin と DSL（ADR-016）"
        layout { mainKotlin("modules/analysis-code-gen-gradle-plugin", "gradle") / "AnalysisCodegen*".ktFile() }
        "ビルドスクリプトの classpath に AA・エンジンを載せない（GRD-21）".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`("org.gradle.**")
            `import`("javax.inject.**")
            // project-model の JSON（ProjectModel を Worker へ渡す。ADR-063）。AA・エンジンは引き続き不可
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`(KOTLINX_SERIALIZATION)
            `import`("org.jetbrains.kotlin.gradle.**")
            `import`("me.tbsten.analysis.code.gen.gradle.**")
            `import`("me.tbsten.analysis.code.gen.model.**")
            allow(anythingElse)
        }
    }
    "GradlePluginEngineClassLoaderPool".role {
        summary = "エンジンと AA の ClassLoader を daemon の中で使い回す pool（CCH-04、ADR-084）。ClassLoader を作るので java.net を使う"
        layout { mainKotlin("modules/analysis-code-gen-gradle-plugin", "gradle") / "EngineClassLoaderPool".ktFile() }
        "AA・エンジンを import せず、JDK だけを使う（GRD-21）".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            allow(anythingElse)
        }
    }
    "GradlePluginEnginePreloadList".role {
        summary = "エンジンの ClassLoader が cold start で先読みするクラス名の一覧（1 行 1 クラス。ADR-144、scripts/preload で作る）"
        layout { "modules/analysis-code-gen-gradle-plugin/src/main/resources/me/tbsten/analysis/code/gen/gradle" / "engine-preload-classes.txt".file() }
    }
    "KspBridgeApi".role {
        summary = "Hybrid Processor の公開 API（実験的。ADR-017）"
        layout { mainKotlin("modules/analysis-code-gen-ksp-bridge-api", "ksp/hybrid") / "*".ktFile() }
        "公式 KSP API・AA・processor-api だけを使う".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`("com.google.devtools.ksp.**")
            `import`(KOTLIN_COMPILER)
            `import`("me.tbsten.analysis.code.gen.processor.**")
            `import`("me.tbsten.analysis.code.gen.ksp.hybrid.**")
            allow(anythingElse)
        }
    }
    "TestingApi".role {
        summary = "利用者向けのテスト補助の公開部分（CodegenTest など。ADR-021）"
        layout {
            val testingDir = mainKotlin("modules/analysis-code-gen-testing", "testing")
            testingDir {
                "{Codegen*,*Engine}".ktFile()
                "gradle" / "Gradle*".ktFile()
            }
        }
        "エンジン・TestKit・kct を包み、利用者に公開する".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("org.gradle.testkit.**")
            `import`("com.google.devtools.ksp.**")
            `import`(KOTLIN_COMPILER)
            `import`("me.tbsten.analysis.code.gen.**")
            allow(anythingElse)
        }
    }
    "TestingRunner".role {
        summary = "テスト補助の内部実装。エンジンごとのランナー（*TestRunner）"
        layout { mainKotlin("modules/analysis-code-gen-testing", "testing") / "internal" / "*TestRunner".ktFile() }
        "エンジン・kct を呼ぶ".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("com.google.devtools.ksp.**")
            `import`(KOTLIN_COMPILER)
            `import`("me.tbsten.analysis.code.gen.**")
            allow(internal, anythingElse)
            allow(private, anythingElse)
        }
    }
    "TestingIsolation".role {
        summary = "テスト補助の内部実装。kct・KSP2 を AA と分けて動かす ClassLoader（Isolated*、ADR-065）"
        layout { mainKotlin("modules/analysis-code-gen-testing", "testing") / "internal" / "Isolated*".ktFile() }
        "JDK の ClassLoader だけで組む".ktFileContent {
            `package`(matchingDirectory)
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            allow(internal, anythingElse)
            allow(private, anythingElse)
        }
    }
}
