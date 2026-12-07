// N: analysisCodeGen + Dagger の Native 書き直し版（real-world-ports:dagger、ADR-037・163）。B は build.bridge.gradle.kts、K は build.ksp.gradle.kts
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    sourceSets {
        main { processor(rw.dagger.native) }
    }
}

dependencies {
    implementation(rw.dagger.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
