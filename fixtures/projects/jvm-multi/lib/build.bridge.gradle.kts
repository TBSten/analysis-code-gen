// B: KSP 版のテスト用 Processor を Bridge で動かす版（-Pacg.fixture.engine=bridge。PERF が KSP2 の build.ksp.gradle.kts と比べる。ADR-037）
plugins {
    alias(libs.plugins.kotlin.jvm)
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    arg("tp.processors", "Mapper,Registry")
    arg("tp.registry.name", "LibRegistryHolder")
    arg("tp.registry.package", "fixture.multi.lib.generated")
    sourceSets {
        main { processor(acg.testProcessors.ksp) }
    }
}
