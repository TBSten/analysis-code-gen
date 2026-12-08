@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.fixtures.commonfixture

import me.tbsten.analysis.code.gen.test.architecture.independentBuildFiles
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile

/** 共通フィクスチャ F-* のビルド。新しいフィクスチャを足すときはここにも足す（ADR-027） */
private const val COMMON_FIXTURES = "test/fixtures/projects/{android,java,jvm,jvm-multi,kmp,kmp-custom}"

fun DeclarationContainerScope.commonFixtureGroup() = "CommonFixture".group {
    summary = "共通フィクスチャ F-*。E2E・差分テストが Gradle TestKit で動かす独立したビルド"

    "CommonFixtureSource".role {
        summary = "フィクスチャの Kotlin のソース（TP のアノテーションの写しを含む）"
        layout { COMMON_FIXTURES / "**/src/*/kotlin" / "**" / "*".ktFile() }
    }
    "CommonFixtureJavaSource".role {
        summary = "Java と混在するプロジェクトを再現するための Java のソース"
        layout { COMMON_FIXTURES / "**/src/*/java" / "**" / "*.java".file() }
    }
    "AndroidManifest".role {
        summary = "Android フィクスチャのマニフェスト"
        documented = false
        layout { COMMON_FIXTURES / "**/src/main" / "AndroidManifest.xml".file() }
    }
    independentBuildFiles("CommonFixture", COMMON_FIXTURES, withGradleProperties = true, withKspScript = true, withBridgeScript = true)
}
