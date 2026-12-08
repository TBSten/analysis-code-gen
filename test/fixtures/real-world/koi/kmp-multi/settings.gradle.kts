// RW-KOI: Koin Annotations の KMP 複数モジュールのサンプル（ADR-037）。-Pacg.fixture.engine=native|bridge|ksp で実行系を切り替える
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-koin-kmp-multi"

// :data の @Module を :app の @Module(includes = …) が取り込む
include(":data", ":app")
