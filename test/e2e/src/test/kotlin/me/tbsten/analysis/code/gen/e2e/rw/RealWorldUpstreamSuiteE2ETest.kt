package me.tbsten.analysis.code.gen.e2e.rw

import io.kotest.matchers.shouldBe
import me.tbsten.analysis.code.gen.e2e.support.SampleEngine
import me.tbsten.analysis.code.gen.e2e.support.TestReport
import me.tbsten.analysis.code.gen.e2e.support.UpstreamSuite
import me.tbsten.analysis.code.gen.testfoundation.E2ESpec

// 5.20 実用 Processor の E2E（RW）のうち、上流のテストスイートを Bridge で流すもの（B3）。ADR-100
// shard-weight: 80
// 1 ケースが 3〜6 分かかる（KSP2 と Bridge で 2 回ビルドする）ので、RealWorldE2ETest と別のクラスにして CI の分割（ADR-106）で別の job に入れる

/** 上流のテストスイートを KSP2 と Bridge で流し、Bridge でも同じ件数が全部通る（テストが黙って減っていない）。 */
private fun upstreamSuiteShouldPassOnBridge(
    id: String,
    vararg tasks: String,
) {
    val dir = UpstreamSuite.checkout(id)
    UpstreamSuite.run(dir, SampleEngine.Ksp2, "clean", *tasks)
    val expected = TestReport.read(dir)
    expected.passedSomething shouldBe true

    UpstreamSuite.run(dir, SampleEngine.Bridge, "clean", *tasks)
    val actual = TestReport.read(dir)
    actual.tests shouldBe expected.tests
    actual.failures shouldBe 0
    actual.errors shouldBe 0
}

class RealWorldUpstreamSuiteE2ETest : E2ESpec({
    case("RW-CRM-B3", "cream.kt（Bridge）: cream.kt 自身のテストスイートが Bridge 上で通る") {
        upstreamSuiteShouldPassOnBridge("CRM", ":test:allTests")
    }

    case("RW-MSH-B3", "Moshi（Bridge）: Moshi の KSP 向けテストスイートが Bridge 上で通る") {
        // 上流の KSP 向けテスト（kotlin/tests と kotlin/tests/codegen-only）を取り込んだ土台で流す。上流のタスク名（`:moshi-kotlin-tests:test` など）は
        // 実在せず、上流のビルドは Gradle 7・Kotlin 1.8 前提で動かせないため（ADR-100）
        upstreamSuiteShouldPassOnBridge("MSH", ":tests:test", ":codegen-only:test")
    }

    case("RW-KIN-B3", "kotlin-inject（Bridge）: kotlin-inject 自身のテストスイートが Bridge 上で通る") {
        // 上流の統合テストは :integration-tests:ksp（ADR-100 で、ADR-037 の想定名 kotlin-inject-test から実在の名前に直した）と、companion 版
        upstreamSuiteShouldPassOnBridge("KIN", ":integration-tests:ksp:jvmTest", ":integration-tests:ksp-companion:jvmTest")
    }

    case("RW-KOI-B3", "Koin Annotations（Bridge）: Koin Annotations 自身のテストスイートが Bridge 上で通る") {
        // 上流のテスト（examples/test.sh と同じ）。`jvmTest` は上流に無い名前だったので、実在のタスクに直した（ADR-100）
        upstreamSuiteShouldPassOnBridge(
            "KOI",
            ":other-ksp:test",
            ":coffee-maker:test",
            ":coffee-maker-glob:test",
            ":compile-perf:test",
            ":android-coffee-maker:testDebugUnitTest",
        )
    }
})
