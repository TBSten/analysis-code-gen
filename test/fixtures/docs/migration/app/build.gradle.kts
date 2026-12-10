plugins {
    kotlin("jvm") version "2.5.0"
    id("me.tbsten.analysis.code.gen") version "0.1.0"
    application
}

dependencies {
    analysisCodeGen(project(":hello-ksp-processor"))
}

analysisCodeGen {
    arg("hello.verbose", "true")
}

application { mainClass = "com.example.MainKt" }
