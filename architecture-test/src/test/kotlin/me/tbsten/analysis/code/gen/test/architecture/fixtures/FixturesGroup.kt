package me.tbsten.analysis.code.gen.test.architecture.fixtures

import me.tbsten.analysis.code.gen.test.architecture.independentBuildFiles
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile
import me.tbsten.katachi.dsl.kotlin.ktsFile

/** 共通フィクスチャ F-* のビルド。新しいフィクスチャを足すときはここにも足す（ADR-027） */
private const val COMMON_FIXTURES = "fixtures/projects/{android,java,jvm,jvm-multi,kmp,kmp-custom}"

/** 実用 Processor のサンプル（fixtures/real-world/<Processor>/<サンプル>、ADR-037） */
private const val REAL_WORLD_SAMPLES = "fixtures/real-world/*/*"

/** docs のコード例の出所になるビルド。docs の区分に合わせる（ADR-031） */
private const val DOC_FIXTURES = "fixtures/docs/{guides,install,migrate-kct,migration,quick-start,testing}"

fun DeclarationContainerScope.fixturesGroup() = "Fixtures".group {
    summary = "テストと docs が使う独立したビルドとデータ（ADR-027、ADR-031）"

    "CommonFixture".group {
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

    "RealWorldSample".group {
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

    "RealWorldUpstream".group {
        summary = "上流 Processor 自身のテストスイートを Bridge で流すための差分と初期化スクリプト（ADR-100）"

        "UpstreamPatch".role {
            summary = "上流のビルドの KSP を analysisCodeGen に替える差分（git apply で当てる）"
            documented = false
            layout { "fixtures/real-world/upstream" / "*.patch".file() }
        }
        "UpstreamInitScript".role {
            summary = "上流のビルドに取得元を足す Gradle の初期化スクリプト"
            documented = false
            layout { "fixtures/real-world/init" / "*.init.gradle".ktsFile() }
        }
    }

    "FixtureBuildSupport".group {
        summary = "フィクスチャの settings が共通で使う settings plugin のビルド"
        documented = false

        "FixtureSettingsPlugin".role {
            summary = "フィクスチャの settings に共通の設定を足す settings plugin"
            layout { "fixtures/projects/build-support/src/main/kotlin" / "acg.*.settings.gradle".ktsFile() }
        }
        independentBuildFiles("FixtureBuildSupport", "fixtures/projects/build-support")
    }

    "DocFixture".group {
        summary = "docs のコード例の出所。check_snippets が docs と一致するかを検査する（ADR-031）"

        "DocFixtureSource".role {
            // 移行の前後を並べるビルド（migrate-kct/{before,after}・migration/real-world/<processor>/{before,after}）は 1 段深い
            summary = "docs に載せるコード例のソース"
            layout { DOC_FIXTURES / "**/src/*/kotlin" / "**" / "*".ktFile() }
        }
        "DocFixtureServiceRegistration".role {
            summary = "コード例の Processor を ServiceLoader に登録するファイル"
            documented = false
            layout { DOC_FIXTURES / "**/src/main/resources/META-INF/services" / "*".file() }
        }
        "DocFixtureReadme".role {
            summary = "コード例のビルドの説明（どの docs のページに対応するか）"
            documented = false
            layout { DOC_FIXTURES / "README.md".file() }
        }
        "DocFixtureExpected".role {
            summary = "コード例が生成するはずのコード（ゴールデン）"
            documented = false
            layout { "fixtures/docs/*/expected" / "**" / "*".ktFile() }
        }
        independentBuildFiles("DocFixture", DOC_FIXTURES, withGradleProperties = true)
    }

    "FixturesReadme".role {
        summary = "フィクスチャの一覧と使い方"
        layout { "fixtures" / "README.md".file() }
    }
    "TargetProcessorList".role {
        summary = "移植・検証する既存 Processor の一覧（ADR-019）"
        layout { "fixtures/processors" / "processors.toml".file() }
    }
    "LargeFixtureGenerator".role {
        summary = "F-LARGE を生成するスクリプト（生成物は .gitignore で除外）"
        documented = false
        layout { "fixtures/scripts" / "gen_large.py".file() }
    }
    "LargeFixtureInput".role {
        summary = "F-LARGE の生成が読む依存の一覧"
        documented = false
        layout { "fixtures/large" / "deps-*.txt".file() }
    }
}
