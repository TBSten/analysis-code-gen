// Dagger の Native 版（RW-DAG-N1・N2、ADR-019・037・163）。processor-api と AA は実行時にエンジンが渡すので compileOnly。
// 生成コードは Dagger と同じ JavaPoet の版で組み立てる（書式まで KSP2 + Dagger と同じにするため）
import org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode

plugins {
    id("acg.library")
    id("acg.analysis-api")
    id("acg.fixture-publish")
}

dependencies {
    compileOnly(project(":analysis-code-gen-processor-api"))
    implementation(libs.dagger.javapoet)
}

kotlin {
    // 内部モジュール（Moshi・Koin の Native 版と同じ）
    explicitApi = ExplicitApiMode.Disabled
    compilerOptions {
        optIn.addAll("org.jetbrains.kotlin.analysis.api.KaExperimentalApi")
        freeCompilerArgs.addAll("-Xsuppress-version-warnings")
    }
}
