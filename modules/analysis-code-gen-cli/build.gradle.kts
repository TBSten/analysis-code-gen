plugins {
    id("acg.jvm")
    id("acg.analysis-api")
}

dependencies {
    // ⭐️ AA の実行時の一式。Worker と同じく、エンジンより前に置く（kotlin-compiler-embeddable と同名のクラスがあるため。ADR-060・075）
    runtimeOnly(libs.bundles.aa.runtime) { isTransitive = false }
    implementation(project(":analysis-code-gen-processing-engine"))
    implementation(libs.kotlinx.serialization.json)
}
