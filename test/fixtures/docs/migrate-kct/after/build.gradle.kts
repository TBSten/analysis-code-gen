// 移行後: ガイドの手順どおり、kotlin-compile-testing を analysisCodeGen の testing に替える
plugins {
    kotlin("jvm") version "2.4.21"
}

dependencies {
    compileOnly("com.google.devtools.ksp:symbol-processing-api:2.3.15")
    testImplementation("me.tbsten.analysis.code.gen:analysis-code-gen-testing:0.1.0")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }
