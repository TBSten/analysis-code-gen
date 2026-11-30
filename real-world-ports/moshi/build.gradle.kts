// Moshi codegen の Native 版（RW-MSH-N1、XD-12・14、ADR-019・037・079・102）。processor-api と AA は実行時にエンジンが渡すので compileOnly。
// 上流の生成層（api/）は写したコードで、KotlinPoet・Moshi・ASM を上流と同じ版で使う
import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode

plugins {
    id("acg.library")
    id("acg.analysis-api")
    id("acg.fixture-publish")
}

dependencies {
    compileOnly(project(":analysis-code-gen-processor-api"))
    implementation(libs.moshi.kotlinpoet)
    implementation(libs.moshi.runtime)
    implementation(libs.moshi.asm)
}

kotlin {
    // 内部モジュール。上流の api/ は上流どおりの可視性（public）で写してあり、Native 側の書き直し分は internal で書く
    explicitApi = ExplicitApiMode.Disabled
    compilerOptions {
        optIn.addAll(
            "me.tbsten.analysis.code.gen.port.moshi.api.InternalMoshiCodegenApi",
            "org.jetbrains.kotlin.analysis.api.KaExperimentalApi",
        )
        freeCompilerArgs.addAll("-Xcontext-parameters", "-Xsuppress-version-warnings")
    }
}

// 上流から写したコード（api/）は整形しない（上流は 2 スペース字下げ）
ktlint {
    filter {
        exclude { element -> "/port/moshi/api/" in element.file.invariantSeparatorsPath }
    }
}
