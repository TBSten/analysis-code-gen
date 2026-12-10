plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
}

dependencies {
    analysisCodeGen(project(":hello-processor"))
}
