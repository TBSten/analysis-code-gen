plugins {
    kotlin("jvm") version "2.4.21"
    id("me.tbsten.analysis.code.gen") version "0.1.0"
}

dependencies {
    // Native Processor
    analysisCodeGen(project(":hello-processor"))
    // KSP Processor（KSP Bridge で動く）
    analysisCodeGen("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")
}
