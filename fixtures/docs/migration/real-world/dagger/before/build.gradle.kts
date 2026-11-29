// 移行前: 公式 KSP2 で dagger を動かす
plugins {
    kotlin("jvm") version "2.4.21"
    id("com.google.devtools.ksp") version "2.3.14"
}

dependencies {
    implementation("com.google.dagger:dagger:2.60.1")
    ksp("com.google.dagger:dagger-compiler:2.60.1")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
