// RW-KIN: kotlin-inject の KMP 複数モジュールのサンプル（ADR-037・163）。-Pacg.fixture.engine=native|bridge|ksp で実行系を切り替える
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-kotlin-inject-kmp-multi"

// :core の @Inject の型と @Scope を、:app の @Component が使う
include(":core", ":app")
