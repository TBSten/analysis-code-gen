// RW-MSH-B3: Moshi 自身のテストスイートを動かす土台（ADR-092）。
// Moshi 1.15.2 のビルドは Gradle 7・Kotlin 1.8 の前提で、対応する Kotlin（2.4 以降）では動かせない。そこで、上流のテストのソース
// （`kotlin/tests` と `kotlin/tests/codegen-only`、`extra-moshi-test-module`）をそのまま取り込み、現在の Gradle・Kotlin で
// 公式 KSP2（K）と Bridge（B）の両方で流す。上流の checkout の場所は -Pacg.upstream.dir で受け取る
pluginManagement {
    includeBuild("../../../projects/build-support")
}

plugins {
    id("acg.fixture-settings")
}

rootProject.name = "rw-moshi-upstream"

include(":extra", ":codegen-only", ":tests")
