package me.tbsten.analysis.code.gen.port.dagger

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * Dagger（google/dagger、ADR-019）の Native 版の入口。
 *
 * Dagger の KSP 版（`dagger.internal.codegen.ksp.KspComponentProcessor`）は XProcessing 経由で宣言を読み、JavaPoet で Java を出す。
 * ここは宣言の読み取りを AA で書き直し、生成する Java の形・名前・書式は上流と同じにした（ADR-164）。
 */
public class DaggerNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor =
        DaggerNativeProcessor(environment.logger)
}
