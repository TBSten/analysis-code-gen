// RW-KIN: kotlin-inject の KMP サンプル（JVM + iOS + JS、ADR-037・088）。-Pacg.fixture.engine=native|bridge|ksp で実行系を切り替える
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-kotlin-inject-kmp"
