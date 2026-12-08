// RW-ROM: Room の Android サンプル（ADR-037）。-Pacg.fixture.engine=bridge|ksp で実行系を切り替える（Room は Native に書き直さない）
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-room-android"

include(":app")
