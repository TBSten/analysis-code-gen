// 移行前: 公式 KSP2 で kotlin-inject を動かす
plugins {
    kotlin("jvm") version "2.5.0"
    id("com.google.devtools.ksp") version "2.3.15"
}

dependencies {
    implementation("me.tatarka.inject:kotlin-inject-runtime:0.9.0")
    ksp("me.tatarka.inject:kotlin-inject-compiler-ksp:0.9.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
