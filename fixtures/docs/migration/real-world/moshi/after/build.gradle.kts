// 移行後: ガイドの手順どおり、`ksp(...)` を `analysisCodeGen(...)` にして KSP の plugin を外す
plugins {
    kotlin("jvm") version "2.4.21"
    id("me.tbsten.analysis.code.gen") version "0.1.0"
}

dependencies {
    implementation("com.squareup.moshi:moshi:1.15.2")
    analysisCodeGen("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
