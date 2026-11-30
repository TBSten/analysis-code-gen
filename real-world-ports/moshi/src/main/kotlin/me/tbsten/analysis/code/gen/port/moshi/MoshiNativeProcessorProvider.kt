package me.tbsten.analysis.code.gen.port.moshi

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * Moshi codegen（square/moshi の moshi-kotlin-codegen、ADR-019）の Native 版の入口。
 *
 * 生成層（`api/`）は上流を写したもの、`@JsonClass` のクラスを読む層は AA で書き直したもの（ADR-102）。
 * 上流と同じ入力を受け付け、同じ生成物・診断を出す（XD-12・14 が K と比べる）。
 */
public class MoshiNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor = MoshiNativeProcessor()
}
