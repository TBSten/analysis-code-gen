// 移行後: ガイドの手順どおり、`ksp(...)` を `analysisCodeGen(...)` にして KSP の plugin を外す
plugins {
    kotlin("jvm") version "2.4.21"
    id("me.tbsten.analysis.code.gen") version "0.1.0"
}

dependencies {
    implementation("com.google.dagger:dagger:2.60.1")
    analysisCodeGen("com.google.dagger:dagger-compiler:2.60.1")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
