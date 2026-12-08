// 移行後: ガイドの手順どおり、`ksp(...)` を `analysisCodeGen(...)` にして KSP の plugin を外す
plugins {
    kotlin("jvm") version "2.4.21"
    id("me.tbsten.analysis.code.gen") version "0.1.0"
}

dependencies {
    implementation("io.insert-koin:koin-core:4.1.0")
    implementation("io.insert-koin:koin-annotations:2.3.1")
    analysisCodeGen("io.insert-koin:koin-ksp-compiler:2.3.1")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
