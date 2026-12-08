@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.fixtures.realworldsample

import me.tbsten.analysis.code.gen.test.architecture.independentBuildFiles
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile

/** 実用 Processor のサンプル（test/fixtures/real-world/<Processor>/<サンプル>、ADR-037） */
private const val REAL_WORLD_SAMPLES = "test/fixtures/real-world/*/*"

fun DeclarationContainerScope.realWorldSampleGroup() = "RealWorldSample".group {
    summary = "実用 Processor（ADR-019）のサンプル。RW の E2E が K・B・N で同じ実行時テストを流す独立したビルド（ADR-037）"

    "RealWorldSampleSource".role {
        summary = "Processor の注釈を付けたサンプルのソース。1 ファイル 1 宣言でファイル名 = 宣言名"
        // JVM は src/main、KMP は src/commonMain。複数モジュールのサンプルはモジュールの下（<module>/src/…）に置く
        layout { REAL_WORLD_SAMPLES / "**/src/{main,commonMain}/kotlin" / "**" / "*".ktFile() }
    }
    "RealWorldSampleTest".role {
        summary = "生成コードを使う実行時テスト。どの実行系でも同じテストが通る"
        layout { REAL_WORLD_SAMPLES / "**/src/{test,commonTest,jvmTest}/kotlin" / "**" / "*Test".ktFile() }
    }
    "RealWorldSampleAndroidManifest".role {
        summary = "Android のサンプル（Room など）のマニフェスト"
        documented = false
        layout { REAL_WORLD_SAMPLES / "**/src/main" / "AndroidManifest.xml".file() }
    }
    independentBuildFiles(
        "RealWorldSample",
        REAL_WORLD_SAMPLES,
        withGradleProperties = true,
        withKspScript = true,
        withBridgeScript = true,
    )
}
