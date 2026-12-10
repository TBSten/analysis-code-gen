plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
}

dependencies {
    // Native Processor
    analysisCodeGen(project(":hello-processor"))
    // KSP Processor（KSP Bridge で動く）
    analysisCodeGen("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")
}
