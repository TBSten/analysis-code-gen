plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
}

dependencies {
    analysisCodeGen(project(":greeting-processor"))
}

analysisCodeGen {
    // 同じ版の Analysis API が手に入らないとき（dev 版の Kotlin など）だけ指定する
    analysisApiVersion = "2.4.20"
}
