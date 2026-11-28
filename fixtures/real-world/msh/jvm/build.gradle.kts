// N: analysisCodeGen + Moshi codegen の Native 書き直し版（real-world-ports:moshi、ADR-037・079）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    sourceSets {
        main { processor(rw.moshi.native) }
    }
}

dependencies {
    implementation(rw.moshi.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
