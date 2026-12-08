// 利用者向けテスト補助（ADR-021）。Processor のテスト API（runCodegenTest / runCodegenScenario）と
// Gradle TestKit のフィクスチャ補助（gradle パッケージ）。コンパイルと KSP2 の実行は analysis-code-gen-testing-kct（kct fork）に任せる
plugins {
    id("acg.library")
    id("acg.dokka")
    id("acg.fixture-publish")
}

dependencies {
    api(project(":analysis-code-gen-processor-api"))
    // ksp(provider) の引数の型
    api(libs.ksp.api)
    // AnalysisCodegen のテストが AA Standalone を動かす実行時の一式（ADR-060）。利用者のテストの classpath に載せる。
    // 同名の org.jetbrains.kotlin.cli.* は for-ide 側を読ませたいので、kotlin-compiler-embeddable（kct 経由）より前に並べる:
    // POM の依存の順が利用者の classpath の順になるので、AA を先に、kct を後に宣言する（どちらも implementation = 利用者の compile には出さない）
    implementation(libs.bundles.aa.runtime) { isTransitive = false }
    implementation(project(":analysis-code-gen-testing-kct"))
    implementation(project(":analysis-code-gen-processing-engine"))
    // ksp(provider) を Bridge で回す（ADR-017・050）。エンジンは ServiceLoader で Frontend を見つける
    runtimeOnly(project(":analysis-code-gen-ksp-bridge"))
    // TestKit は利用者のビルドが持っているものを使う（Maven に公開されていないため compileOnly）
    compileOnly(gradleTestKit())

    testImplementation(gradleTestKit())
}

kotlin {
    compilerOptions {
        optIn.add("org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi")
    }
}

tasks.withType<Test>().configureEach {
    // TestKit のフィクスチャが使う Kotlin（ADR-011）と Maven ミラー（クラウド環境向け、ADR-025）
    providers.gradleProperty("acg.kotlin").orNull?.let { systemProperty("acg.kotlin", it) }
    providers.gradleProperty("acg.mavenMirror").orNull?.let { systemProperty("acg.mavenMirror", it) }
}
