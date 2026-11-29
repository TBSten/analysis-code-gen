package me.tbsten.analysis.code.gen.port.cream

import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamOptionException
import me.tbsten.analysis.code.gen.port.cream.feature.childOptionals.processChildOptionals
import me.tbsten.analysis.code.gen.port.cream.feature.combineFrom.processCombineFrom
import me.tbsten.analysis.code.gen.port.cream.feature.combineMapping.processCombineMapping
import me.tbsten.analysis.code.gen.port.cream.feature.combineTo.processCombineTo
import me.tbsten.analysis.code.gen.port.cream.feature.copyFrom.processCopyFrom
import me.tbsten.analysis.code.gen.port.cream.feature.copyMapping.processCopyMapping
import me.tbsten.analysis.code.gen.port.cream.feature.copyTo.processCopyTo
import me.tbsten.analysis.code.gen.port.cream.feature.copyToChildren.processCopyToChildren
import me.tbsten.analysis.code.gen.port.cream.feature.parentOptional.processParentOptional
import me.tbsten.analysis.code.gen.port.cream.feature.sealedCopy.processSealedCopy
import me.tbsten.analysis.code.gen.port.cream.ks.CodeGenerator
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KsDeclarationBase
import me.tbsten.analysis.code.gen.port.cream.ks.KsEnv
import me.tbsten.analysis.code.gen.port.cream.ks.KsValueParameter
import me.tbsten.analysis.code.gen.port.cream.ks.NativeKspLogger
import me.tbsten.analysis.code.gen.port.cream.ks.Resolver
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions
import me.tbsten.analysis.code.gen.port.cream.options.toCreamOptions
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import org.jetbrains.kotlin.analysis.api.analyze

/**
 * cream.kt の Native 版の入口。上流の `CreamSymbolProcessor`（KSP 版）に当たる（ADR-105）。
 * 1 ラウンドぜんたいを 1 つの `analyze { }` で包み、上流の生成層に KSP 形のシンボルモデル（`ks/`）を渡す。
 */
internal class CreamNativeProcessor(
    private val rawOptions: Map<String, String>,
) : AnalysisCodegenProcessor {
    override fun process(context: AnalysisCodegenRoundContext) {
        val logger = NativeKspLogger(context.logger)
        // オプションの不正は位置のない error にして、このラウンドの処理を飛ばす（上流と同じ）。
        val options: CreamOptions =
            try {
                rawOptions.toCreamOptions()
            } catch (e: InvalidCreamOptionException) {
                logger.error(e.message.orEmpty())
                return
            }
        analyze(context.sourceSet.module) {
            val env = KsEnv(this)
            val carriedOver = context.deferred.mapNotNull { it.pointer.restoreSymbol() }
            val resolver = Resolver(env, context.newFiles, carriedOver)
            val codeGenerator = CodeGenerator(context.codeGenerator)
            val processContext = ProcessContext(resolver, options, codeGenerator, logger)
            val deferred =
                with(processContext) {
                    buildList<KSAnnotated> {
                        addAll(processCopyFrom())
                        addAll(processCopyTo())
                        addAll(processCopyToChildren())
                        addAll(processSealedCopy())
                        addAll(processCombineTo())
                        addAll(processCombineFrom())
                        addAll(processCopyMapping())
                        addAll(processCombineMapping())
                        addAll(processParentOptional())
                        addAll(processChildOptionals())
                    }
                }
            // KSP と同じく、このラウンドで新しいファイルが出なければ次のラウンドは無いので、持ち越しても意味がない
            if (codeGenerator.generatedCount == 0) return@analyze
            deferred
                .mapNotNull {
                    when (it) {
                        is KsDeclarationBase -> it.declarationSymbol
                        is KsValueParameter -> it.symbol
                        else -> null
                    }
                }.distinct()
                .forEach { context.defer(it.createPointer()) }
        }
    }
}
