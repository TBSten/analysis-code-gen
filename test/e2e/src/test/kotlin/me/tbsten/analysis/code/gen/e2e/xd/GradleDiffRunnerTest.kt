package me.tbsten.analysis.code.gen.e2e.xd

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import me.tbsten.analysis.code.gen.differential.EngineKind
import me.tbsten.analysis.code.gen.differential.EngineRun
import me.tbsten.analysis.code.gen.e2e.support.catalog
import me.tbsten.analysis.code.gen.e2e.support.harness
import me.tbsten.analysis.code.gen.e2e.support.needsGradle
import me.tbsten.analysis.code.gen.e2e.support.toDiffInput
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorSet
import me.tbsten.analysis.code.gen.testfoundation.DiffSpec

// 複数 SourceSet の入力を Gradle で K と B にビルドさせて比べる口（ADR-162）の確認（ケース ID なし）。
// XD-04 が同じ口を使う。ここでは「実際にビルドされ、生成物が両側で空でなく、Compilation ごとに分かれて一致する」ことを確かめる
class GradleDiffRunnerTest : DiffSpec({
    "CRM-O-0002（commonMain・appleMain・iosMain）は Gradle で K・B がビルドされ、Compilation ごとの生成物が一致する" {
        val set = ProcessorSet(listOf(ProcessorId.CRM))
        val input = catalog.usable.first { it.id == "CRM-O-0002" }.toDiffInput(set)
        input.needsGradle() shouldBe true
        val result = harness(withNative = false, gradle = true).run(input)
        withClue(result.report()) {
            result.requireCompared(EngineKind.B)
            result.assertRequiredMatch()
            val k = (result.runs.getValue(EngineKind.K) as EngineRun.Completed).output
            val b = (result.runs.getValue(EngineKind.B) as EngineRun.Completed).output
            k.success shouldBe true
            b.success shouldBe true
            // 空どうしの一致にならないよう、JVM と JS の Compilation の両方に生成物があることを見る
            k.sources.keys
                .filter { "/jvmMain/" in it }
                .shouldNotBeEmpty()
            k.sources.keys
                .filter { "/jsMain/" in it }
                .shouldNotBeEmpty()
            b.sources.keys shouldBe k.sources.keys
        }
    }

    "CMN-O-0001（expect / actual を共通・中間・プラットフォームに置く）は Gradle で K・B ともビルドが通って一致する" {
        val set = ProcessorSet(listOf(ProcessorId.CRM))
        val input = catalog.usable.first { it.id == "CMN-O-0001" }.toDiffInput(set)
        input.needsGradle() shouldBe true
        val result = harness(withNative = false, gradle = true).run(input)
        withClue(result.report()) {
            result.requireCompared(EngineKind.B)
            result.assertRequiredMatch()
            // 同じプロセス内では SourceSet が 1 つで失敗していた入力。Gradle では K も B も通る
            (result.runs.getValue(EngineKind.K) as EngineRun.Completed).output.success shouldBe true
            (result.runs.getValue(EngineKind.B) as EngineRun.Completed).output.success shouldBe true
        }
    }
})
