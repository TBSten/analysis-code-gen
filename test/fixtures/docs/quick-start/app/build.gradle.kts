plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
    application
}

dependencies {
    analysisCodeGen(project(":hello-processor"))
}

application { mainClass = "com.example.MainKt" }
