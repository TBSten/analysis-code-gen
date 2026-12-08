// RW-CMB: Hilt + Room + Moshi を同じ Android アプリに適用するサンプル（ADR-037）。-Pacg.fixture.engine=bridge|ksp で実行系を切り替える
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-hilt-room-moshi-android"

include(":app")
