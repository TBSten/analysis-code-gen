package me.tbsten.analysis.code.gen.test.architecture.fixtures

import me.tbsten.analysis.code.gen.test.architecture.fixtures.commonfixture.commonFixtureGroup
import me.tbsten.analysis.code.gen.test.architecture.fixtures.docfixture.docFixtureGroup
import me.tbsten.analysis.code.gen.test.architecture.fixtures.fixturebuildsupport.fixtureBuildSupportGroup
import me.tbsten.analysis.code.gen.test.architecture.fixtures.realworldsample.realWorldSampleGroup
import me.tbsten.analysis.code.gen.test.architecture.fixtures.realworldupstream.realWorldUpstreamGroup
import me.tbsten.katachi.dsl.DeclarationContainerScope

fun DeclarationContainerScope.fixturesGroup() = "Fixtures".group {
    summary = "テストと docs が使う独立したビルドとデータ（ADR-027、ADR-031）"

    commonFixtureGroup()
    realWorldSampleGroup()
    realWorldUpstreamGroup()
    fixtureBuildSupportGroup()
    docFixtureGroup()

    "FixturesReadme".role {
        summary = "フィクスチャの一覧と使い方"
        layout { "test/fixtures" / "README.md".file() }
    }
    "TargetProcessorList".role {
        summary = "移植・検証する既存 Processor の一覧（ADR-019）"
        layout { "test/fixtures/processors" / "processors.toml".file() }
    }
    "LargeFixtureGenerator".role {
        summary = "F-LARGE を生成するスクリプト（生成物は .gitignore で除外）"
        documented = false
        layout { "test/fixtures/scripts" / "gen_large.py".file() }
    }
    "LargeFixtureInput".role {
        summary = "F-LARGE の生成が読む依存の一覧"
        documented = false
        layout { "test/fixtures/large" / "deps-*.txt".file() }
    }
}
