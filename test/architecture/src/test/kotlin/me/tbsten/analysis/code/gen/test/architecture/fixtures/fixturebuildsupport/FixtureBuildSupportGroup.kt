@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.fixtures.fixturebuildsupport

import me.tbsten.analysis.code.gen.test.architecture.independentBuildFiles
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktsFile

fun DeclarationContainerScope.fixtureBuildSupportGroup() = "FixtureBuildSupport".group {
    summary = "フィクスチャの settings が共通で使う settings plugin のビルド"
    documented = false

    "FixtureSettingsPlugin".role {
        summary = "フィクスチャの settings に共通の設定を足す settings plugin"
        layout { "test/fixtures/projects/build-support/src/main/kotlin" / "acg.*.settings.gradle".ktsFile() }
    }
    independentBuildFiles("FixtureBuildSupport", "test/fixtures/projects/build-support")
}
