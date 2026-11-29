// 移行前: 公式 KSP2 で moshi を動かす
plugins {
    kotlin("jvm") version "2.4.21"
    id("com.google.devtools.ksp") version "2.3.14"
}

dependencies {
    implementation("com.squareup.moshi:moshi:1.15.2")
    ksp("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
