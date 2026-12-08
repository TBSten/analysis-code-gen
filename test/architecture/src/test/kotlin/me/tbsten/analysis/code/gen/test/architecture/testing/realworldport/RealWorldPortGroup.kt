@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.testing.realworldport

import me.tbsten.analysis.code.gen.test.architecture.JDK
import me.tbsten.analysis.code.gen.test.architecture.KOTLIN_STDLIB
import me.tbsten.analysis.code.gen.test.architecture.mainKotlin
import me.tbsten.analysis.code.gen.test.architecture.portedFromHeader
import me.tbsten.analysis.code.gen.test.architecture.testing.realworldport.kotlininject.kotlinInjectPortGroup
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.konsist.declarations.ktFileContent

fun DeclarationContainerScope.realWorldPortGroup() = "RealWorldPort".group {
    summary = "実用 Processor（ADR-019）の Native 書き直し版。RW-*-N のケースがサンプルで動かす（ADR-037、ADR-071）"

    kotlinInjectPortGroup()

    "RealWorldPortSource".role {
        summary = "上流の KSP 版を読んで AA と processor-api で書き直した Processor（参考にした上流のパスをコメントに書く。写したコードは別の Role）"
        layout { mainKotlin("test/real-world-ports/*", "port/*") / "*".ktFile() }
        "KSP の API を使わず、processor-api と AA だけで書く".ktFileContent {
            `package`(matchingDirectory)
            `import`("**")
            not.`import`("com.google.devtools.ksp.**")
            allow(anythingElse)
        }
    }
    "RealWorldPortUpstreamPorted".role {
        summary = "上流から写した生成層（Moshi の api/。KotlinPoet で JsonAdapter を組み立てる。ADR-018、ADR-102）。上流との差分を小さく保つ"
        documented = false
        layout { mainKotlin("test/real-world-ports/moshi", "port/moshi/api") / "*".ktFile() }
        portedFromHeader()
        "KSP・AA に触れない（KotlinPoet・Moshi・ASM と JDK だけ）。上流の書き方のまま".ktFileContent {
            `package`(matchingDirectory)
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("com.squareup.**")
            `import`("org.objectweb.asm.**")
            `import`("me.tbsten.analysis.code.gen.port.moshi.api.**")
            allow(anythingElse)
        }
    }
    "RealWorldPortServiceRegistration".role {
        summary = "Native 書き直し版の Provider を ServiceLoader に登録するファイル"
        documented = false
        layout {
            "test/real-world-ports/*/src/main/resources/META-INF/services" / "me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider".file()
        }
    }
    "CreamPortedGeneration".role {
        summary = "上流 cream-ksp から写した生成層（core・feature・options・util。ADR-018、ADR-105）。KSP 形のモデル（ks/）にだけ触れる。上流との差分を小さく保つ"
        documented = false
        layout { mainKotlin("test/real-world-ports/cream", "port/cream") / "{core,feature,options,util}" / "**" / "*".ktFile() }
        portedFromHeader()
        "KSP・AA に触れない（ks/・runtime/ と JDK・Kotlin だけ）。上流の書き方のまま".ktFileContent {
            `package`(matchingDirectory)
            `import`(JDK)
            `import`(KOTLIN_STDLIB)
            `import`("me.tbsten.analysis.code.gen.port.cream.**")
            allow(anythingElse)
        }
    }
    "CreamSymbolModel".role {
        summary = "KSP のシンボル（KSClassDeclaration など）と同じ形の読み取り専用モデルを、AA で実装したもの（ADR-105）。上流の生成層はこれを KSP の型として使う"
        documented = false
        layout { mainKotlin("test/real-world-ports/cream", "port/cream/ks") / "*".ktFile() }
        "KSP の API を使わず、AA と PSI だけで書く".ktFileContent {
            `package`(matchingDirectory)
            fileAnnotation("OptIn")
            `import`("**")
            not.`import`("com.google.devtools.ksp.**")
            allow(anythingElse)
        }
    }
    "CreamRuntimeNames".role {
        summary = "cream-runtime（me.tbsten.cream）の注釈・enum・定数の名前を、依存せずに持つファイル（ADR-105）"
        documented = false
        layout { mainKotlin("test/real-world-ports/cream", "port/cream/runtime") / "*".ktFile() }
    }
}
