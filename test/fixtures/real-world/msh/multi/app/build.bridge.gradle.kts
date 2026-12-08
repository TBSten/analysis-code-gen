// B: analysisCodeGen の Bridge + 元の Moshi codegen。:app（RW-MSH-N3）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    sourceSets {
        main { processor(rw.moshi.codegen) }
    }
}

dependencies {
    api(project(":core"))
    implementation(rw.moshi.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
