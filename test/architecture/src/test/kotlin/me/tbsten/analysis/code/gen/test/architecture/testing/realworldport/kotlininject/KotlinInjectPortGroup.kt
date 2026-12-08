@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing.realworldport.kotlininject

import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.portedFromHeader
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.kotlinInjectPortGroup() = "KotlinInjectPort".group {
    summary = "kotlin-inject の Native 版（test/real-world-ports/kotlin-inject、RW-KIN-N。ADR-163）。上流の生成層を写し、宣言と型を読む層だけ AA で書き直した"

    "KotlinInjectPortedGeneration".role {
        summary = "上流 kotlin-inject から写した生成層（core の生成器と、ast の Ast* の抽象。KotlinPoet で Inject<Component> を組み立てる。ADR-018、ADR-163）。上流との差分を小さく保つ"
        documented = false
        layout { mainKotlin("test/real-world-ports/kotlin-inject", "port/kotlininject") / "{core,ast}" / "**" / "*".ktFile() }
        portedFromHeader()
        "KSP・AA に触れない（Ast* の抽象と KotlinPoet・JDK・Kotlin だけ）。上流の書き方のまま".ktFileContent {
            `package`(matchingDirectory)
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("com.squareup.kotlinpoet.**")
            `import`("me.tbsten.analysis.code.gen.port.kotlininject.**")
            allow(anythingElse)
        }
    }
    "KotlinInjectAstAdapter".role {
        summary = "上流 kotlin-inject の Ast* の抽象（ast/）を AA で実装したもの（ADR-163）。上流の KSP 版（ast/ksp）に当たる。生成層はこれを通して宣言と型を読む"
        documented = false
        layout { mainKotlin("test/real-world-ports/kotlin-inject", "port/kotlininject/aa") / "*".ktFile() }
        "KSP の API を使わず、AA・PSI・KotlinPoet だけで書く".ktFileContent {
            `package`(matchingDirectory)
            `import`("**")
            not.`import`("com.google.devtools.ksp.**")
            allow(anythingElse)
        }
    }
}
