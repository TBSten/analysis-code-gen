@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.product

import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.portedFromHeader
import me.tbsten.analysis.code.gen.test.architecture.product.engine.engineGroup
import me.tbsten.analysis.code.gen.test.architecture.product.publicapi.publicApiGroup
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

// 利用者に届くモジュールのコード（ADR-012、ADR-042）。モジュールと公開範囲の対応は README のモジュール表。
// 各 Role の ktFileContent は「パッケージ = ディレクトリ」と、ADR-012 の依存方向を import の許可リストで守る
fun DeclarationContainerScope.productGroup() = "Product".group {
    summary = "利用者に届くモジュールのコード。公開しうるモジュールは analysis-code-gen- で始まる"

    publicApiGroup()
    engineGroup()

    "PublicApiDump".role {
        summary = "公開モジュールの ABI dump（API-15、ADR-097）。API を変えたら ./gradlew updateLegacyAbi で更新する"
        documented = false
        layout { "modules/analysis-code-gen-{processor-api,gradle-plugin,testing,ksp-bridge-api}/api" / "analysis-code-gen-*.api".file() }
    }
    "TestingKct".role {
        summary = "kotlin-compile-testing の fork から移植したコード（ADR-021）。手で直さず porting/kct/vendor.py で取り込む"
        documented = false
        layout { mainKotlin("modules/analysis-code-gen-testing-kct", "testing/kct") / "*".ktFile() }
        portedFromHeader()
    }
    "TestingKctServiceRegistration".role {
        summary = "移植した kct のコンパイラプラグインを ServiceLoader に登録するファイル"
        documented = false
        layout {
            "modules/analysis-code-gen-testing-kct/src/main/resources/META-INF/services" / "org.jetbrains.kotlin.compiler.plugin.*".file()
        }
    }
}
