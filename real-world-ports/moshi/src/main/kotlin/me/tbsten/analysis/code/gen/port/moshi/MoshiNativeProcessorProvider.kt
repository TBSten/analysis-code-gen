package me.tbsten.analysis.code.gen.port.moshi

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider

/**
 * Moshi codegen（square/moshi の moshi-kotlin-codegen、ADR-019）の Native 書き直し版の入口。
 *
 * KSP 版（`JsonClassSymbolProcessorProvider`）を読んで、AA で書き直したもの。範囲は
 * `@JsonClass(generateAdapter = true)` を付けた、主コンストラクタを持つ通常のクラス（data class など）と、
 * `@Json(name)`・既定値・null 許容・入れ子・型引数つきの型（`List<T>` など）。範囲外は error にする（ADR-079）。
 */
public class MoshiNativeProcessorProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor = MoshiNativeProcessor()
}
