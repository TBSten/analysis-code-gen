// N: analysisCodeGen + Koin Annotations の Native 書き直し版（real-world-ports:koin、ADR-037・079）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    sourceSets {
        main { processor(rw.koin.native) }
    }
}

dependencies {
    implementation(rw.koin.core)
    implementation(rw.koin.annotations)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
