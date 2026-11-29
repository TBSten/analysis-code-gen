package me.tbsten.analysis.code.gen.port.moshi

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import me.tbsten.analysis.code.gen.port.moshi.api.AdapterGenerator
import me.tbsten.analysis.code.gen.port.moshi.api.Options.OPTION_GENERATED
import me.tbsten.analysis.code.gen.port.moshi.api.Options.OPTION_GENERATE_PROGUARD_RULES
import me.tbsten.analysis.code.gen.port.moshi.api.Options.POSSIBLE_GENERATED_NAMES
import me.tbsten.analysis.code.gen.port.moshi.api.PropertyGenerator
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.Dependencies
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

// 参考: square/moshi@7f957b18ea123b7bb2ffc9d3c079e680eecf15e1:moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/ksp/
//   JsonClassSymbolProcessorProvider.kt（@JsonClass(generateAdapter = true) のクラスごとに JsonAdapter を作る流れ。
//   KSP の Resolver を AA に、出力を CodeGenerator に置き換えて書き直した。生成層は api/ に写した上流のものをそのまま使う。ADR-102）

internal class MoshiNativeProcessor : AnalysisCodegenProcessor {
    private var optionChecked = false

    override fun process(context: AnalysisCodegenRoundContext) {
        val log = Log(context.logger)
        val generatedOption =
            context.options[OPTION_GENERATED]?.also {
                if (!optionChecked) {
                    log.check(it in POSSIBLE_GENERATED_NAMES, null) {
                        "Invalid option value for $OPTION_GENERATED. Found $it, allowable values are ${POSSIBLE_GENERATED_NAMES.keys}."
                    }
                }
            }
        optionChecked = true
        val generateProguardRules = context.options[OPTION_GENERATE_PROGUARD_RULES]?.toBooleanStrictOrNull() ?: true
        val generatedAnnotation =
            generatedOption?.let {
                AnnotationSpec
                    .builder(ClassName.bestGuess(it))
                    .addMember("value = [%S]", "com.squareup.moshi.kotlin.codegen.ksp.JsonClassSymbolProcessor")
                    .addMember("comments = %S", "https://github.com/square/moshi")
                    .build()
            }

        analyze(context.sourceSet.module) {
            for (file in context.newFiles) {
                for (psi in file.collectDescendantsOfType<KtDeclaration>()) {
                    if (psi !is KtClassOrObject && psi !is KtProperty && psi !is KtNamedFunction && psi !is KtTypeAlias) continue
                    // 関数の中のプロパティ・関数は KSP でも対象外。ローカルのクラスは対象になり、targetType が error にする
                    if (psi !is KtClassOrObject && psi.parent !is KtFile && psi.parent !is KtClassBody) continue
                    val declaration = psi.symbol
                    val annotation = declaration.annotations[JSON_CLASS_ID].firstOrNull() ?: continue
                    val args = annotation.arguments.associate { it.name.asString() to it.expression }
                    val generator = (args["generator"] as? KaAnnotationValue.ConstantValue)?.value?.value as? String ?: ""
                    if (generator.isNotEmpty()) continue
                    if ((args["generateAdapter"] as? KaAnnotationValue.ConstantValue)?.value?.value != true) continue

                    // KSP の getSymbolsWithAnnotation は、クラス以外の宣言（プロパティ・関数・型の別名）も返す。上流はそれを「Kotlin のクラスでない」と error にして、ラウンドを打ち切る
                    val symbol = declaration as? KaNamedClassSymbol
                    if (symbol == null || psi !is KtClassOrObject) {
                        log.error("@JsonClass can't be applied to ${qualifiedNameOf(declaration)}: must be a Kotlin class", psi)
                        return@analyze
                    }
                    try {
                        val adapterGenerator = adapterGenerator(log, psi, symbol) ?: return@analyze
                        val prepared =
                            adapterGenerator.prepare(generateProguardRules) { spec ->
                                spec
                                    .toBuilder()
                                    .apply { generatedAnnotation?.let(::addAnnotation) }
                                    .build()
                            }
                        val dependencies = Dependencies.isolating(file)
                        context.codeGenerator.generateKotlin(
                            prepared.spec.packageName,
                            prepared.spec.name,
                            dependencies,
                            prepared.spec.toString(),
                        )
                        prepared.proguardConfig?.let { config ->
                            val out = StringBuilder()
                            config.writeTo(out)
                            context.codeGenerator.generateResource(
                                "${config.outputFilePathWithoutExtension(config.targetClass.canonicalName)}.pro",
                                dependencies,
                                out.toString().toByteArray(Charsets.UTF_8),
                            )
                        }
                    } catch (e: Exception) {
                        log.error("Error preparing ${symbol.name.asString()}: ${e.stackTrace.joinToString("\n")}")
                    }
                }
            }
        }
    }

    private fun qualifiedNameOf(symbol: KaDeclarationSymbol): String? =
        when (symbol) {
            is KaClassLikeSymbol -> symbol.classId?.asSingleFqName()?.asString()
            is KaCallableSymbol -> symbol.callableId?.asSingleFqName()?.asString()
            else -> null
        }

    private fun KaSession.adapterGenerator(
        log: Log,
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
    ): AdapterGenerator? {
        val type = targetType(psi, symbol, log) ?: return null

        val properties = mutableMapOf<String, PropertyGenerator>()
        for (property in type.properties.values) {
            val generator = generatorOf(property, log, psi)
            if (generator != null) properties[property.name] = generator
        }

        for ((name, parameter) in type.constructor.parameters) {
            if (type.properties[parameter.name] == null && !parameter.hasDefault) {
                log.error("No property for required constructor parameter $name", psi)
                return null
            }
        }

        // コンストラクタのパラメータを持つプロパティを先に並べる
        val sortedProperties =
            properties.values.sortedBy {
                if (it.hasConstructorParameter) it.target.parameterIndex else Integer.MAX_VALUE
            }
        return AdapterGenerator(type, sortedProperties)
    }
}
