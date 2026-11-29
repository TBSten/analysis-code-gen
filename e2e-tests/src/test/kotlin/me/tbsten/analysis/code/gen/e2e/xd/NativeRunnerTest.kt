package me.tbsten.analysis.code.gen.e2e.xd

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.tbsten.analysis.code.gen.differential.EngineKind
import me.tbsten.analysis.code.gen.differential.EngineRun
import me.tbsten.analysis.code.gen.e2e.support.catalog
import me.tbsten.analysis.code.gen.e2e.support.harness
import me.tbsten.analysis.code.gen.e2e.support.toDiffInput
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorSet
import me.tbsten.analysis.code.gen.testfoundation.DiffSpec

// ACG-80: 三者差分ハーネスの N（NativeRunner、ADR-023・037）が、移植版を動かして K と比べられることの確認。ケース ID の無い補助テスト（進捗に数えない）

class NativeRunnerTest : DiffSpec({
    "移植版のある Processor は N が動き、移植版の範囲の入力なら K と必須の観点が一致する" {
        val set = ProcessorSet(listOf(ProcessorId.CRM))
        val result = harness().run(catalog.usable.first { it.id == "CRM-O-0001" }.toDiffInput(set))
        val n = result.runs.getValue(EngineKind.N).shouldBeInstanceOf<EngineRun.Completed>()
        n.output.success shouldBe true
        n.output.sources.isNotEmpty() shouldBe true
        result.requireCompared(EngineKind.N)
        result.comparison(EngineKind.N).requiredMismatches shouldBe emptyList()
    }

    "移植版の無い Processor（Room）では N を動かさず、比較は飛ばす" {
        val set = ProcessorSet(listOf(ProcessorId.ROM))
        val background = catalog.usable.first { it.background }
        val result = harness().run(background.toDiffInput(set))
        result.runs.getValue(EngineKind.N).shouldBeInstanceOf<EngineRun.Unavailable>()
        result.comparison(EngineKind.N).skipped shouldBe true
    }
})
