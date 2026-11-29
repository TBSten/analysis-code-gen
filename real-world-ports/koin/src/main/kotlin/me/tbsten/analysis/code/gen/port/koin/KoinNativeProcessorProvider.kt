package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * Koin Annotations（InsertKoinIO/koin-annotations、ADR-019）の Native 版の入口。
 *
 * KSP 版（`org.koin.compiler.BuilderProcessorProvider`）の生成層（スキャナ・Writer・タグ・設定検査）をそのまま移植し、
 * KSP の `Resolver` だけを AA の読み取り（[KoinResolver]）に置き換えた。全注釈・全オプションが上流と同じ生成物になる（ADR-102）。
 */
public class KoinNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor =
        KoinNativeProcessor(environment.logger, environment.options)
}
