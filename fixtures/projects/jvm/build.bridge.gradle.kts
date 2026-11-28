// F-JVM を Bridge（KSP 版のテスト用 Processor をそのまま analysisCodeGen で動かす）でビルドする版（-Pacg.fixture.engine=bridge）。
// PERF・MEM-03 が KSP2（build.ksp.gradle.kts）と比べる相手。TP-Body は KSP 版が無いので外す
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    arg("tp.processors", "Mapper,Registry,Chain,Defer,Resource")
    sourceSets {
        main { processor(acg.testProcessors.ksp) }
        test { processor(acg.testProcessors.ksp) }
    }
}

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
