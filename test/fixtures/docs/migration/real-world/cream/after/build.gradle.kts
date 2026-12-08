// 移行後: ガイドの手順どおり、`ksp(...)` を `analysisCodeGen(...)` にして KSP の plugin を外す
plugins {
    kotlin("jvm") version "2.4.21"
    id("me.tbsten.analysis.code.gen") version "0.1.0"
}

dependencies {
    implementation("me.tbsten.cream:cream-runtime:0.10.0")
    analysisCodeGen("me.tbsten.cream:cream-ksp:0.10.0")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
