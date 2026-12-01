@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing.casetests

import me.tbsten.analysis.code.gen.test.architecture.CASE_ASPECTS
import me.tbsten.analysis.code.gen.test.architecture.CASE_SPECS
import me.tbsten.analysis.code.gen.test.architecture.testKotlin
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.caseTestsGroup() = "CaseTests".group {
    summary = "テストケース一覧の ID に結び付いたテスト。観点（ID の接頭辞）ごとのパッケージに置く（ADR-034、ADR-038）"

    val aspects = CASE_ASPECTS.joinToString(",", "{", "}")
    "E2ECaseTest".role {
        summary = "AA に触れない E / P / U のケーステスト（e2e-tests）"
        layout { testKotlin("e2e-tests", "e2e") / aspects / "*{Test,Tests}".ktFile() }
        "AA の型に触れない（ADR-034）。ケースは AcgSpec の種別の基底クラスに書く".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`("**")
            not.`import`("org.jetbrains.kotlin.analysis.**")
            required(`class`, "*Test*").superclass(CASE_SPECS)
            allow(anythingElse)
        }
    }
    "E2ESmokeTest".role {
        summary = "e2e-tests の足場が動くことを確かめる、ケース ID の無いテスト"
        layout { testKotlin("e2e-tests", "e2e") / "*Test".ktFile() }
    }
    "E2ESupport".role {
        summary = "e2e-tests のケーステストが共通で使う補助（フィクスチャの操作・観察・ビルド結果の読み取り）"
        layout {
            val e2eDir = testKotlin("e2e-tests", "e2e")
            e2eDir {
                "support" / "*".ktFile()
                aspects / "*Support".ktFile()
            }
        }
        "AA の型に触れない（ADR-034）".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`("**")
            not.`import`("org.jetbrains.kotlin.analysis.**")
            allow(anythingElse)
        }
    }
    "EngineCaseTest".role {
        summary = "AA の型に触れる I / U のケーステスト（engine-tests。CI でだけコンパイルできる）"
        layout { testKotlin("engine-tests", "enginetests") / aspects / "*{Test,Tests}".ktFile() }
        "ケースは AcgSpec の種別の基底クラスに書く".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`("**")
            required(`class`, "*Test*").superclass(CASE_SPECS)
            allow(anythingElse)
        }
    }
    "EngineTestSupport".role {
        summary = "engine-tests のケーステストが共通で使う補助"
        layout {
            val engineDir = testKotlin("engine-tests", "enginetests")
            engineDir {
                "support" / "*".ktFile()
                aspects / "*Support".ktFile()
            }
        }
    }
}
