// kotlin-inject の Native 版（RW-KIN-N1・N2、ADR-019・037・163）。processor-api と AA は実行時にエンジンが渡すので compileOnly。
// 上流の生成層（core・ast）は写したコードで、上流と同じ版の KotlinPoet を使う。宣言を読む層（aa/）は AA で書き直した
import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode

plugins {
    id("acg.library")
    id("acg.analysis-api")
    id("acg.fixture-publish")
}

dependencies {
    compileOnly(project(":analysis-code-gen-processor-api"))
    implementation(libs.kotlininject.kotlinpoet)
}

kotlin {
    // 内部モジュール。上流から写した core・ast は上流どおりの可視性（public）で、Native 側の書き直し分は internal で書く
    explicitApi = ExplicitApiMode.Disabled
    compilerOptions {
        optIn.add("org.jetbrains.kotlin.analysis.api.KaExperimentalApi")
        freeCompilerArgs.addAll("-Xsuppress-version-warnings")
    }
}

// 上流から写したコード（core・ast）は整形しない（上流の書式のまま、差分を小さく保つ）
ktlint {
    filter {
        exclude { element ->
            val path = element.file.invariantSeparatorsPath
            "/port/kotlininject/core/" in path || "/port/kotlininject/ast/" in path
        }
    }
}
