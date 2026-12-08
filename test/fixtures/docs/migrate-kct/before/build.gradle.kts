// 移行前: 本家の kotlin-compile-testing（kctfork）で KSP の Processor をテストする
plugins {
    kotlin("jvm") version "2.4.21"
}

dependencies {
    compileOnly("com.google.devtools.ksp:symbol-processing-api:2.3.15")
    testImplementation("dev.zacsweers.kctfork:core:0.14.0")
    testImplementation("dev.zacsweers.kctfork:ksp:0.14.0")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
