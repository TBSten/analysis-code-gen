@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.fixtures.realworldupstream

import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktsFile

fun DeclarationContainerScope.realWorldUpstreamGroup() = "RealWorldUpstream".group {
    summary = "上流 Processor 自身のテストスイートを Bridge で流すための差分と初期化スクリプト（ADR-100）"

    "UpstreamPatch".role {
        summary = "上流のビルドの KSP を analysisCodeGen に替える差分（git apply で当てる）"
        documented = false
        layout { "test/fixtures/real-world/upstream" / "*.patch".file() }
    }
    "UpstreamInitScript".role {
        summary = "上流のビルドに取得元を足す Gradle の初期化スクリプト"
        documented = false
        layout { "test/fixtures/real-world/init" / "*.init.gradle".ktsFile() }
    }
}
