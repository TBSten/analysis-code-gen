package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * Koin Annotations（InsertKoinIO/koin-annotations、ADR-019）の Native 書き直し版の入口。
 *
 * KSP 版（`org.koin.compiler.BuilderProcessorProvider`）を読んで、AA で書き直したもの。範囲は
 * `@Module`（`includes`・`createdAtStart`）・`@ComponentScan`・`@Single`・`@Factory`（`binds`・`createdAtStart`）で、
 * 範囲外の注釈・引数・オプションは黙って違うコードを作らないよう error にする（ADR-079）。
 */
public class KoinNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor =
        KoinNativeProcessor(environment.options)
}
