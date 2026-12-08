// RW-MSH-N3: Moshi codegen の複数モジュールのサンプル（ADR-037・167）。-Pacg.fixture.engine=native|bridge|ksp で実行系を切り替える
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-moshi-multi"

// :core の @JsonClass（Address）を、:app の @JsonClass（Person）が使う。どちらのモジュールも自分の adapter を作る
include(":core", ":app")
