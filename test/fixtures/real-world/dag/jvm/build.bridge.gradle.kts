// B: analysisCodeGen の Bridge + 元の Dagger（ADR-050）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    sourceSets {
        main { processor(rw.dagger.compiler) }
    }
}

dependencies {
    implementation(rw.dagger.runtime)
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
