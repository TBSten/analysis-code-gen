@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing.foundation

import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_COMPILER
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.testKotlin
import me.tbsten.analysis.code.gen.test.architecture.testing.foundation.testprocessor.testProcessorGroup
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.foundationGroup() = "Foundation".group {
    summary = "テストを書くための基盤（基底クラス・PBT・差分ハーネス・テスト用 Processor）"

    "TestFoundation".role {
        summary = "ケース ID 付きテストの基底クラス（AcgSpec など）と PendingCase（ADR-030）"
        layout { mainKotlin("test/foundation", "testfoundation") / "*".ktFile() }
        "AA・エンジンに依存しない（どのテストモジュールからも使うため）".ktFileContent {
            `package`(matchingDirectory)
            `import`("**")
            not.`import`(KOTLIN_COMPILER)
            allow(anythingElse)
        }
    }
    "CaseChecker".role {
        summary = "テストケース一覧とテストの宣言を突き合わせる checkCaseIds の実装"
        layout { mainKotlin("test/foundation", "testfoundation") / "check" / "Case*".ktFile() }
    }
    "CaseCheckerSupport".role {
        summary = "checkCaseIds のエントリポイントと CSV の読み書き"
        layout { mainKotlin("test/foundation", "testfoundation") / "check" / "{Main,Csv}".ktFile() }
    }
    "OsCaseJobs".role {
        summary = "OS 別のケース（CaseOs）を流す job が .github/workflows にあるかの検査（ADR-089）"
        layout { mainKotlin("test/foundation", "testfoundation") / "check" / "OsJobs".ktFile() }
    }
    "PbtFoundation".role {
        summary = "PBT の生成器・縮小・seed・試行数の自動調整（ADR-022）。領域ごとのサブパッケージに置く"
        layout { mainKotlin("test/pbt", "pbt") / "{catalog,change,compile,kmp,processor,run,source}" / "*".ktFile() }
    }
    "PbtProcessorOptions".role {
        summary = "PBT が組み合わせる Processor のオプションの一覧"
        layout { "test/pbt/src/main/resources/pbt" / "options.tsv".file() }
    }
    "DifferentialHarness".role {
        summary = "K / B / N の三者の出力を比べる差分ハーネス（ADR-023）"
        layout { mainKotlin("test/differential", "differential") / "*".ktFile() }
        "エンジンの内部（AA）に触れず、ランナー越しに比べる".ktFileContent {
            `package`(matchingDirectory)
            `import`("**")
            not.`import`(KOTLIN_COMPILER)
            allow(anythingElse)
        }
    }
    testProcessorGroup()
    "ModuleTest".role {
        summary = "基盤・テスト補助のモジュール自身の単体テスト（ケース ID を持たない素の FreeSpec を含む）"
        layout {
            testKotlin("modules/analysis-code-gen-testing", "testing") / "**" / "*Test".ktFile()
            testKotlin("test/foundation", "testfoundation") / "**" / "*Test".ktFile()
            testKotlin("test/pbt", "pbt") / "**" / "*Test".ktFile()
            testKotlin("test/differential", "differential") / "*Test".ktFile()
            testKotlin("test/processors/core", "testprocessors") / "*Test".ktFile()
        }
    }
    "ModuleTestInput".role {
        summary = "単体テストが読む入力（テスト用の Processor・入力の組・サンプルの spec）"
        layout {
            testKotlin("modules/analysis-code-gen-testing", "testing") / "*Provider".ktFile()
            testKotlin("test/differential", "differential") / "*Inputs".ktFile()
            testKotlin("test/foundation", "testfoundation") / "Samples".ktFile()
        }
    }
    "PbtTestCatalog".group {
        summary = "PBT の単体テストが読む、入力パターンカタログの縮小版"
        documented = false

        "PbtTestCatalogIndex".role {
            summary = "縮小版カタログの索引"
            layout { "test/pbt/src/test/resources/catalog-fixture" / "index.json".file() }
        }
        "PbtTestCatalogPattern".role {
            summary = "縮小版カタログの入力パターン"
            layout {
                "test/pbt/src/test/resources/catalog-fixture/patterns/*" / "[A-Z][A-Z][A-Z]-O-[0-9][0-9][0-9][0-9]".ktFile()
            }
        }
    }
    "PbtRegressionNote".role {
        summary = "PBT の回帰の置き場の説明（見つかった反例はここに溜まる）"
        documented = false
        layout { "test/pbt/src/test/resources/pbt/regressions" / "README.txt".file() }
    }
}
