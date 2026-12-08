package me.tbsten.analysis.code.gen.e2e.rw

import me.tbsten.analysis.code.gen.e2e.support.RealWorldSample
import me.tbsten.analysis.code.gen.e2e.support.SampleEngine
import me.tbsten.analysis.code.gen.e2e.support.measureFullCodegen
import me.tbsten.analysis.code.gen.e2e.support.shouldNotBeSlowerThan
import me.tbsten.analysis.code.gen.testfoundation.BenchSpec

// RW-ALL-P1: 各 Processor の Bridge 版で、サンプルの全件処理の時間が KSP2 以下。計測の決まりは PERF と同じ（ADR-037）

private fun bridgeShouldNotBeSlowerThanKsp2(
    processorId: String,
    sample: String,
) {
    val dir = RealWorldSample.open(processorId, sample).projectDir
    val k = measureFullCodegen(dir, SampleEngine.Ksp2, "$processorId/$sample/K")
    val b = measureFullCodegen(dir, SampleEngine.Bridge, "$processorId/$sample/B")
    shouldNotBeSlowerThan("RW-ALL-P1", b, k)
}

private fun nativeShouldNotBeSlowerThanKsp2(
    processorId: String,
    sample: String,
) {
    val dir = RealWorldSample.open(processorId, sample).projectDir
    val k = measureFullCodegen(dir, SampleEngine.Ksp2, "$processorId/$sample/K")
    val n = measureFullCodegen(dir, SampleEngine.Native, "$processorId/$sample/N")
    shouldNotBeSlowerThan("RW-ALL-P2", n, k)
}

class RealWorldBenchTest : BenchSpec({
    case(
        "RW-ALL-P1",
        "cream.kt・Moshi・Koin・kotlin-inject の Bridge 版で全件処理の時間が KSP2 以下",
    ) {
        listOf("CRM", "MSH", "KOI", "KIN").forEach { bridgeShouldNotBeSlowerThanKsp2(it, "jvm") }
    }

    // Room / Dagger は M3。同じケース ID の 2 本目で、マイルストーンは一覧の M 列の最初の値（M2）に合わせる（ADR-030）
    case(
        "RW-ALL-P1",
        "Room・Dagger・Hilt の Bridge 版で全件処理の時間が KSP2 以下",
    ) {
        bridgeShouldNotBeSlowerThanKsp2("ROM", "android")
        bridgeShouldNotBeSlowerThanKsp2("DAG", "jvm")
        bridgeShouldNotBeSlowerThanKsp2("DAG", "hilt-android")
    }

    // 候補 CB-7（ADR-169）。Native の書き直し版（cream.kt・Moshi・Koin）を、KSP2 と同じサンプルで比べる（設計書 13.3）。M は「任意」
    case("RW-ALL-P2", "cream.kt・Moshi・Koin の Native 版で全件処理の時間が KSP2 以下（end-to-end の KSP2 比）") {
        listOf("CRM", "MSH", "KOI").forEach { nativeShouldNotBeSlowerThanKsp2(it, "jvm") }
    }
})
