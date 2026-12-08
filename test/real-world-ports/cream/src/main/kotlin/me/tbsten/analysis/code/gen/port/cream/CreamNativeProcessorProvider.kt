package me.tbsten.analysis.code.gen.port.cream

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * cream.kt（TBSten/cream、ADR-019）の Native 版の入口。
 *
 * 上流の生成層（core・feature・options・util）を写して使い、KSP のシンボルを読む部分は、同じ形のモデルを AA で実装して差し替えた
 * （ADR-105）。10 種類の注釈と 6 つのオプションすべてを、上流と同じ生成物にする。
 */
public class CreamNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor =
        CreamNativeProcessor(environment.options)
}
