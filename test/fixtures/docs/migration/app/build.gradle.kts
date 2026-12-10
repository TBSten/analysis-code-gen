plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
    application
}

dependencies {
    analysisCodeGen(project(":hello-ksp-processor"))
}

analysisCodeGen {
    arg("hello.verbose", "true")
}

application { mainClass = "com.example.MainKt" }
