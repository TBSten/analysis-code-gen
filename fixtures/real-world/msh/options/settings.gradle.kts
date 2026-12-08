// RW-MSH-N2: Moshi codegen の Processor オプション（moshi.generateProguardRules）が効くサンプル（ADR-037・167）。-Pacg.fixture.engine=native|bridge|ksp で実行系を切り替える
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-moshi-options"
