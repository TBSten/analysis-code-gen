@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing.kspcompatibility

import me.tbsten.analysis.code.gen.test.architecture.CASE_SPECS
import me.tbsten.analysis.code.gen.test.architecture.portedFromHeader
import me.tbsten.analysis.code.gen.test.architecture.testKotlin
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile

fun DeclarationContainerScope.kspCompatibilityGroup() = "KspCompatibility".group {
    summary = "KSP 公式テスト（KSPT-*）の取り込み（ADR-024）"

    "KsptProcessor".role {
        summary = "KSP の公式テストから移植したテスト用 Processor。ファイル名とパッケージは上流のまま"
        documented = false
        layout { "ksp-compatibility-tests/src/kspt/kotlin/com/google/devtools/ksp/processor" / "*".ktFile() }
        portedFromHeader()
    }
    "KsptBridgeProcessor".role {
        summary = "KSP2 の実装型に依存する KSPT のテスト用 Processor を、Bridge の型に替えて写したもの（ADR-078）"
        documented = false
        layout {
            "ksp-compatibility-tests/src/kspt/kotlin/me/tbsten/analysis/code/gen/kspcompatibilitytests/kspt/bridge" / "*".ktFile()
        }
        portedFromHeader()
    }
    "KsptTest".role {
        summary = "KSPT-* を KSP2 と Bridge で走らせるテストとランナー"
        layout { testKotlin("ksp-compatibility-tests", "kspcompatibilitytests/kspt") / "{Kspt*,*Runner}".ktFile() }
    }
    "KsptTestData".role {
        summary = "KSPT-* の入力（上流の testData をそのまま写したもの）"
        documented = false
        layout { "ksp-compatibility-tests/src/test/resources/kspt/testData" / "**" / "*".ktFile() }
        portedFromHeader()
    }
    "KsptCaseList".role {
        summary = "取り込んだ KSPT-* の一覧（import_kspt.py が書く）"
        documented = false
        layout { "ksp-compatibility-tests/src/test/resources/kspt" / "cases.csv".file() }
    }
    "KsptBridgeEnabledList".role {
        summary = "Bridge で有効にした KSPT-* の一覧（Bridge の実装が進むと増える）"
        documented = false
        layout { "ksp-compatibility-tests/src/test/resources/kspt" / "bridge-enabled.txt".file() }
    }
}
