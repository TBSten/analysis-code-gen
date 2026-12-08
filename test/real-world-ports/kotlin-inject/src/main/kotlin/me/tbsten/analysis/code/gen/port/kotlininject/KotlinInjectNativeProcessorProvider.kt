package me.tbsten.analysis.code.gen.port.kotlininject

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * kotlin-inject（evant/kotlin-inject、ADR-019）の Native 版の入口。
 *
 * KSP 版（`me.tatarka.inject.compiler.ksp.InjectProcessorProvider`）の生成層（core と ast の抽象）をそのまま移植し、
 * KSP の Resolver が返す宣言と型の読み取りだけを AA（`aa/AaAst.kt`）に置き換えた（ADR-163）。
 */
public class KotlinInjectNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor =
        KotlinInjectNativeProcessor(environment.logger, environment.options)
}
