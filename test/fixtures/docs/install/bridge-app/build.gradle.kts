plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
}

dependencies {
    implementation("com.squareup.moshi:moshi:1.15.2")
    analysisCodeGen("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")
}

analysisCodeGen {
    arg("moshi.generated", "javax.annotation.Generated")
}
