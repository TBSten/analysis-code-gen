@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing

import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.testKotlin
import me.tbsten.analysis.code.gen.test.architecture.testing.casetests.caseTestsGroup
import me.tbsten.analysis.code.gen.test.architecture.testing.foundation.foundationGroup
import me.tbsten.analysis.code.gen.test.architecture.testing.kspcompatibility.kspCompatibilityGroup
import me.tbsten.analysis.code.gen.test.architecture.testing.realworldport.realWorldPortGroup
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile

// テスト基盤とテストコード（ADR-021〜023、ADR-027、ADR-030、ADR-034、ADR-038）。どれも公開しない内部モジュール
fun DeclarationContainerScope.testingGroup() = "Testing".group {
    summary = "進捗を測るためのテスト基盤とテストコード。公開しない"

    foundationGroup()
    caseTestsGroup()
    kspCompatibilityGroup()
    realWorldPortGroup()

    "BenchmarksModule".role {
        summary = "性能測定のモジュール（中身は今後）"
        layout { mainKotlin("test/bench", "benchmarks") / "*Module".ktFile() }
    }
    "ArchitectureTest".role {
        summary = "katachi によるファイルの置き場所の定義と検査（ADR-041）"
        layout {
            val definitionDir = testKotlin("test/architecture", "test/architecture")
            definitionDir {
                "{ProjectArchitecture,ProjectArchitectureTest,*Support}".ktFile()
                "**" / "*Group".ktFile()
            }
        }
    }
}
