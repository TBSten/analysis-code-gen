package me.tbsten.analysis.code.gen.port.kotlininject

import com.intellij.psi.PsiFile
import com.squareup.kotlinpoet.FileSpec
import me.tbsten.analysis.code.gen.port.kotlininject.aa.AaAstProvider
import me.tbsten.analysis.code.gen.port.kotlininject.aa.AaClass
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstClass
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstFunction
import me.tbsten.analysis.code.gen.port.kotlininject.core.COMPONENT
import me.tbsten.analysis.code.gen.port.kotlininject.core.FailedToGenerateException
import me.tbsten.analysis.code.gen.port.kotlininject.core.InjectGenerator
import me.tbsten.analysis.code.gen.port.kotlininject.core.KMP_COMPONENT_CREATE
import me.tbsten.analysis.code.gen.port.kotlininject.core.KmpComponentCreateGenerator
import me.tbsten.analysis.code.gen.port.kotlininject.core.Options
import me.tbsten.analysis.code.gen.port.kotlininject.core.PROVIDES
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.CodeGenerator
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import me.tbsten.analysis.code.gen.processor.Dependencies
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction

// Ported-From ではなく、上流の入口（InjectProcessor・ProcessInject・ProcessKmpComponentCreate）を AA と processor-api で書き直したもの（参考: ksp/ の 3 ファイル）
internal class KotlinInjectNativeProcessor(
    private val logger: CodegenLogger,
    options: Map<String, String>,
) : AnalysisCodegenProcessor {
    private val options = Options.from(options)

    /** invalid（型が解決できない）で持ち越した @Component のクラスを持つファイル。次のラウンドで読み直す（engine の defer は、解決できないまま残ると error になる。ADR-014）。 */
    private val retryPaths = LinkedHashSet<String>()

    /** 生成済みの @Component（同じクラスを 2 度生成しない）。 */
    private val generated = HashSet<String>()

    override fun process(context: AnalysisCodegenRoundContext) {
        val files =
            if (context.round == 1) {
                context.allFiles
            } else {
                val fresh = context.newFiles
                val freshPaths = fresh.mapTo(HashSet()) { it.virtualFilePath }
                fresh + context.allFiles.filter { it.virtualFilePath in retryPaths && it.virtualFilePath !in freshPaths }
            }
        analyze(context.sourceSet.module) {
            val provider = AaAstProvider(this, logger)
            val generator = InjectGenerator(provider, options)
            val output = Output(context.codeGenerator)

            val components = componentsIn(files, provider).filter { it.symbol.classId.toString() !in generated }
            var deferred =
                components.filterNot { component ->
                    val valid = isValid(component.symbol)
                    if (valid) generate(component, provider, generator, output)
                    valid
                }
            if (context.round == 1) processKmpComponentCreate(context.allFiles, provider, output)

            // この Processor がこのラウンドで何も作らなかったら、これが最後のラウンド。上流の `finish()` と同じく、検証を飛ばして作れるだけ作る
            if (deferred.isNotEmpty() && output.count == 0) {
                deferred.forEach { generate(it, provider, generator, output) }
                deferred = emptyList()
            }
            retryPaths.clear()
            deferred.mapNotNullTo(retryPaths) { it.psiFile?.virtualFilePath }
        }
    }

    private class Output(
        private val codeGenerator: CodeGenerator,
    ) {
        var count = 0
            private set

        fun write(file: FileSpec) {
            val content = StringBuilder().also { file.writeTo(it) }.toString()
            // 生成物は、ほかのクラス（依存する型）にも左右されるので、全ファイルに依存させる（ADR-015）
            codeGenerator.generateKotlin(file.packageName, file.name, Dependencies.all, content)
            count++
        }
    }

    private fun KaSession.componentsIn(
        files: List<KtFile>,
        provider: AaAstProvider,
    ): List<AaClass> {
        val result = ArrayList<AaClass>()

        fun visit(declaration: KtClassOrObject) {
            if (declaration.annotationEntries.isNotEmpty()) {
                val aa = provider.classOf(declaration)
                if (aa != null && aa.hasAnnotation(COMPONENT.packageName, COMPONENT.simpleName)) result += aa
            }
            declaration.declarations.filterIsInstance<KtClassOrObject>().forEach(::visit)
        }
        files.forEach { file -> file.declarations.filterIsInstance<KtClassOrObject>().forEach(::visit) }
        return result
    }

    private fun generate(
        component: AaClass,
        provider: AaAstProvider,
        generator: InjectGenerator,
        output: Output,
    ) {
        val name = component.symbol.classId.toString()
        if (!generated.add(name)) return
        try {
            output.write(generator.generate(component as AstClass))
        } catch (e: FailedToGenerateException) {
            provider.error(e.message.orEmpty(), e.element)
            // 続けて、ほかのエラーも出す
        }
    }

    // ---- @KmpComponentCreate（上流の ProcessKmpComponentCreate）----

    private fun KaSession.processKmpComponentCreate(
        files: List<KtFile>,
        provider: AaAstProvider,
        output: Output,
    ) {
        val byComponent = LinkedHashMap<AstClass, MutableList<AstFunction>>()
        for (file in files) {
            for (declaration in file.declarations.filterIsInstance<KtNamedFunction>()) {
                if (declaration.annotationEntries.isEmpty()) continue
                val symbol = declaration.symbol as? KaNamedFunctionSymbol ?: continue
                val function = provider.functionOf(symbol)
                if (!function.hasAnnotation(KMP_COMPONENT_CREATE.packageName, KMP_COMPONENT_CREATE.simpleName)) continue
                // 生成した actual にも @KmpComponentCreate が付くので、無視する
                if (function.isActual && symbol.getExpectsForActual().isNotEmpty()) continue
                if (!function.isExpect) {
                    provider.error("${function.name} should be an expect fun", function)
                    continue
                }
                val returnType = function.returnType
                if (returnType.isError) continue
                val componentClass = returnType.resolvedType().toAstClass()
                if (!componentClass.hasAnnotation(COMPONENT.packageName, COMPONENT.simpleName)) {
                    provider.error("${function.name}'s return type should be a type annotated with @Component", function)
                    continue
                }
                byComponent.getOrPut(componentClass) { ArrayList() }.add(function)
            }
        }
        val generator = KmpComponentCreateGenerator(provider, options)
        byComponent.forEach { (componentType, functions) -> output.write(generator.generate(componentType, functions)) }
    }

    // ---- 検証（上流の ProcessInject.validate = KSValidateVisitor。ここでは型が解決できているかだけを見る）----

    private fun KaSession.isValid(symbol: KaClassSymbol): Boolean = classValid(symbol, HashSet())

    private fun KaSession.classValid(
        symbol: KaClassSymbol,
        visited: MutableSet<KaClassSymbol>,
    ): Boolean {
        if (!visited.add(symbol)) return true
        if (symbol.superTypes.any { typeHasError(it) }) return false
        if ((symbol.psi as? KtClassOrObject) != null) {
            if (!annotationsResolved(symbol)) return false
            // 上流の述語: private でなく、abstract か @Provides の関数・プロパティだけ見る。入れ子のクラスは見ない
            for (member in symbol.declaredMemberScope.callables) {
                when (member) {
                    is KaNamedFunctionSymbol -> {
                        if (member.visibility == KaSymbolVisibility.PRIVATE) continue
                        val provides = member.annotations.any { it.classId?.asSingleFqName()?.asString() == PROVIDES.canonicalName }
                        if (!(member.modality == KaSymbolModality.ABSTRACT || provides)) continue
                        if (typeHasError(member.returnType) || member.valueParameters.any { typeHasError(it.returnType) }) return false
                    }
                    is KaPropertySymbol -> {
                        if (member.visibility == KaSymbolVisibility.PRIVATE) continue
                        val provides =
                            member.getter?.annotations?.any { it.classId?.asSingleFqName()?.asString() == PROVIDES.canonicalName } ?: true
                        if (!(member.modality == KaSymbolModality.ABSTRACT || provides)) continue
                        if (typeHasError(member.returnType)) return false
                    }
                    else -> Unit
                }
            }
        }
        // 親のクラスも見る
        return symbol.superTypes.all { type ->
            ((type as? KaClassType)?.symbol as? KaClassSymbol)?.let { classValid(it, visited) } ?: true
        }
    }

    /** クラスに書いた注釈がすべて解決できる（クラスが無い注釈があれば false）。 */
    private fun annotationsResolved(symbol: KaClassSymbol): Boolean {
        val psi = symbol.psi as? KtClassOrObject ?: return true
        return psi.annotationEntries.all { entry -> symbol.annotations.any { it.psi == entry && it.classId != null } }
    }

    private fun typeHasError(type: KaType): Boolean =
        type is KaErrorType ||
            (type is KaClassType && type.typeArguments.any { projection -> projection.type?.let(::typeHasError) == true })
}

private val PsiFile.virtualFilePath: String get() = virtualFile?.path ?: name
