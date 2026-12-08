package me.tbsten.analysis.code.gen.port.cream.ks

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import me.tbsten.analysis.code.gen.processor.CodeGenerator as NativeCodeGenerator
import me.tbsten.analysis.code.gen.processor.Dependencies as NativeDependencies

// KSP の Resolver・CodeGenerator・Dependencies・KSPLogger と同じ形の入口（ADR-105）。実体は Native の Processor API。

/** KSP の `Dependencies`。生成ファイルが、どの入力ファイルから作られたかを表す。 */
internal class Dependencies(
    val aggregating: Boolean,
    vararg val originatingFiles: KSFile,
) {
    fun toNative(): NativeDependencies {
        val files = originatingFiles.map { it.psiFile }
        return if (aggregating) NativeDependencies.aggregating(files) else NativeDependencies.isolating(files)
    }
}

/** KSP の `CodeGenerator.createNewFile`。閉じたときに Native の `generateKotlin` に渡す。 */
internal class CodeGenerator(
    private val native: NativeCodeGenerator,
) {
    /** このラウンドで作ったファイルの数。0 なら次のラウンドは来ないので、持ち越しは意味がない。 */
    var generatedCount: Int = 0
        private set

    fun createNewFile(
        dependencies: Dependencies,
        packageName: String,
        fileName: String,
    ): OutputStream =
        object : ByteArrayOutputStream() {
            private var closed = false

            override fun close() {
                if (closed) return
                closed = true
                generatedCount++
                native.generateKotlin(packageName, fileName, dependencies.toNative(), toString(Charsets.UTF_8))
            }
        }
}

/** KSP の `KSPLogger`。診断の位置はノードの PSI。 */
internal class NativeKspLogger(
    private val native: CodegenLogger,
) : KSPLogger {
    override fun logging(
        message: String,
        symbol: KSNode?,
    ) = native.logging(message, symbol?.psi)

    override fun info(
        message: String,
        symbol: KSNode?,
    ) = native.info(message, symbol?.psi)

    override fun warn(
        message: String,
        symbol: KSNode?,
    ) = native.warn(message, symbol?.psi)

    override fun error(
        message: String,
        symbol: KSNode?,
    ) = native.error(message, symbol?.psi)

    override fun exception(e: Throwable) = native.exception(e)
}

/**
 * KSP の `Resolver`。`getSymbolsWithAnnotation` だけを持つ（cream が使うのはこれだけ）。
 * 対象は、このラウンドの新しいファイルの宣言（関数の本体の中は見ない）と、前のラウンドから持ち越したシンボル。
 */
internal class Resolver(
    private val env: KsEnv,
    private val files: List<KtFile>,
    private val carriedOver: List<KaSymbol>,
) {
    fun getSymbolsWithAnnotation(annotationName: String): Sequence<KSAnnotated> {
        val candidates = LinkedHashSet<KSAnnotated>()
        files.forEach { file -> env.ka { collect(file.declarations, candidates) } }
        carriedOver.forEach { symbol -> env.ka { env.annotatedOf(symbol) }?.let(candidates::add) }
        return candidates.filter { candidate -> candidate.annotations.any { it.fullName() == annotationName } }.asSequence()
    }

    private fun collect(
        declarations: List<KtDeclaration>,
        into: MutableSet<KSAnnotated>,
    ) {
        declarations.forEach { declaration ->
            env.annotatedOf(declaration)?.let(into::add)
            when (declaration) {
                is KtClassOrObject -> {
                    declaration.primaryConstructorParameters.forEach { parameter ->
                        env.annotatedOf(parameter)?.let(into::add)
                        // `val` / `var` つきの引数は、プロパティにだけ付く注釈（`@Target(PROPERTY)`）のためにプロパティも対象にする
                        env.generatedProperty(parameter)?.let(into::add)
                    }
                    collect(declaration.declarations, into)
                }
                is KtNamedFunction -> declaration.valueParameters.forEach { env.annotatedOf(it)?.let(into::add) }
                else -> Unit
            }
        }
    }
}

private fun KsEnv.annotatedOf(declaration: KtDeclaration): KSAnnotated? =
    ka {
        when (declaration) {
            is KtClassOrObject -> (declaration.symbol as? org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol)?.let { cls(it) }
            is KtNamedFunction -> function(declaration.symbol)
            is KtProperty -> (declaration.symbol as? org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol)?.let { property(it) }
            is KtTypeAlias -> typeAlias(declaration.symbol)
            is KtParameter ->
                (declaration.symbol as? org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol)?.let {
                    parameterOf(
                        it,
                    )
                }
            else -> null
        }
    }

private fun KsEnv.generatedProperty(parameter: KtParameter): KSAnnotated? =
    ka {
        ((parameter.symbol as? org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol)?.generatedPrimaryConstructorProperty)
            ?.let { property(it) }
    }

private fun KsEnv.parameterOf(symbol: org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol): KSAnnotated {
    val owner = ka { symbol.containingDeclaration } as? org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
    return parameter(symbol, owner?.let(::function))
}

private fun KsEnv.annotatedOf(symbol: KaSymbol): KSAnnotated? =
    when (symbol) {
        is org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol -> cls(symbol)
        is org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol -> function(symbol)
        is org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol -> property(symbol)
        is org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol -> typeAlias(symbol)
        is org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol -> parameterOf(symbol)
        else -> null
    }

@Suppress("unused")
private fun unused(context: AnalysisCodegenRoundContext) = Unit
