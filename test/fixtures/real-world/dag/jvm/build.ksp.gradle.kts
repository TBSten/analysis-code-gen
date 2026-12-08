// K: 公式 KSP2 + 元の Dagger（比較の基準）
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ksp)
}

dependencies {
    implementation(rw.dagger.runtime)
    ksp(rw.dagger.compiler)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
