// RW-DAG: Hilt の Android サンプル（ADR-037）。-Pacg.fixture.engine=bridge|ksp で実行系を切り替える（Dagger / Hilt は Native に書き直さない）
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-hilt-android"

include(":app", ":lib")
