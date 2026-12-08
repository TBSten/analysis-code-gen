@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture.fixtures.docfixture

import me.tbsten.analysis.code.gen.test.architecture.independentBuildFiles
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.DeclarationContainerScope
import me.tbsten.katachi.dsl.kotlin.ktFile

/** docs のコード例の出所になるビルド。docs の区分（test/fixtures/docs/<区分>）ごとに 1 つ。区分を足してもここは直さない（ADR-031、ADR-119） */
private const val DOC_FIXTURES = "test/fixtures/docs/*"

fun DeclarationContainerScope.docFixtureGroup() = "DocFixture".group {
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
        layout { "test/fixtures/docs/*/expected" / "**" / "*".ktFile() }
    }
    independentBuildFiles("DocFixture", DOC_FIXTURES, withGradleProperties = true)
}
