// N: analysisCodeGen + kotlin-inject の Native 書き直し版（real-world-ports:kotlin-inject、ADR-037・163）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    sourceSets {
        main { processor(rw.kotlinInject.native) }
    }
}

dependencies {
    implementation(rw.kotlinInject.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
