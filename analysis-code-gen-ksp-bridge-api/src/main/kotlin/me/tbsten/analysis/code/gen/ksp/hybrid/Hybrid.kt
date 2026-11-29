@file:OptIn(ExperimentalAnalysisCodegenApi::class, InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.ksp.hybrid

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSType
import me.tbsten.analysis.code.gen.processor.ExperimentalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.processor.HybridExposure
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtFile

/**
 * Hybrid Processor の API（ADR-017）。KSP Processor の中から、必要な箇所だけ AA / PSI を使う。
 *
 * - スコープの中だけで `KaSymbol` / `KaType` を使う。戻り値で外に出さない（HYB-03）
 * - 素の KSP では [HybridNotSupportedException]。[isAnalysisCodegenBridge] で分岐できる（HYB-04）
 * - 1:1 に対応しないものは [UnsupportedHybridConversionException]（HYB-02）
 * - ここで読んだファイルは KSP の `Dependencies` に明示する（HYB-05）
 */
@ExperimentalAnalysisCodegenApi
public fun <R> KSDeclaration.withAnalysis(block: KaSession.(KaDeclarationSymbol) -> R): R =
    hybridAccessOf(this, "KSDeclaration").withAnalysisOf(this) { block(it as KaDeclarationSymbol) }

@ExperimentalAnalysisCodegenApi
public fun <R> KSType.withAnalysis(block: KaSession.(KaType) -> R): R =
    hybridAccessOf(this, "KSType").withAnalysisOf(this) { block(it as KaType) }

@ExperimentalAnalysisCodegenApi
public fun <R> KSFile.withAnalysis(block: KaSession.(KtFile) -> R): R =
    hybridAccessOf(this, "KSFile").withAnalysisOf(this) { block(it as KtFile) }

/** analysisCodeGen の KSP Bridge 上で動いているか。 */
@ExperimentalAnalysisCodegenApi
public val Resolver.isAnalysisCodegenBridge: Boolean get() = isBridgeObject(this)

@ExperimentalAnalysisCodegenApi
public class HybridNotSupportedException(message: String) : UnsupportedOperationException(message)

@ExperimentalAnalysisCodegenApi
public class UnsupportedHybridConversionException(message: String) : IllegalArgumentException(message)

/**
 * analysis-code-gen-ksp-bridge の KS 実装クラスが実装する内部用の口。[withAnalysis] はこれを探す。
 */
@InternalAnalysisCodegenApi
public interface HybridAnalysisAccess {
    public fun <R> withAnalysisOf(
        target: Any,
        block: KaSession.(Any) -> R,
    ): R
}

/** Bridge の KS 実装クラスが入っているパッケージ。ここに属するオブジェクトなら Bridge 上で動いている。 */
private const val BRIDGE_PACKAGE = "me.tbsten.analysis.code.gen.ksp.bridge."

private fun isBridgeObject(target: Any): Boolean = target.javaClass.name.startsWith(BRIDGE_PACKAGE)

/**
 * [target] から [HybridAnalysisAccess] を取り出す。
 *
 * - Bridge の外（素の KSP）なら [HybridNotSupportedException]（HYB-04）
 * - Bridge の KS オブジェクトでも AA に 1:1 で対応しないもの（エラー型・Java のファイルなど）は
 *   [UnsupportedHybridConversionException]（HYB-02）
 */
private fun hybridAccessOf(
    target: Any,
    kind: String,
): HybridAnalysisAccess {
    if (target is HybridAnalysisAccess) {
        // ⭐️ Processor に AA の値が渡りうる印（ADR-101）
        HybridExposure.markExposed()
        return target
    }
    if (isBridgeObject(target)) {
        throw UnsupportedHybridConversionException(
            "この $kind（${target.javaClass.simpleName}）は AA のシンボル・型・ファイルに 1:1 で対応しないため、withAnalysis は使えません",
        )
    }
    throw HybridNotSupportedException(
        "withAnalysis は analysisCodeGen の KSP Bridge 上でだけ使えます（${target.javaClass.name} は素の KSP の実装です）。" +
            "Resolver.isAnalysisCodegenBridge で分岐してください",
    )
}
