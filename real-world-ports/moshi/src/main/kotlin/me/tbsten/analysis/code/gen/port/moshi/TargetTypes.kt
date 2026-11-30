package me.tbsten.analysis.code.gen.port.moshi

import com.intellij.psi.PsiElement
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import me.tbsten.analysis.code.gen.port.moshi.api.TargetConstructor
import me.tbsten.analysis.code.gen.port.moshi.api.TargetParameter
import me.tbsten.analysis.code.gen.port.moshi.api.TargetProperty
import me.tbsten.analysis.code.gen.port.moshi.api.TargetType
import me.tbsten.analysis.code.gen.port.moshi.api.unwrapTypeAlias
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.components.mapToJvmTypeDescriptor
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtParameter

// 参考: square/moshi@7f957b18ea123b7bb2ffc9d3c079e680eecf15e1:moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/ksp/
//   {TargetTypes,KspUtil,AppliedType}.kt（@JsonClass のクラスから TargetType を作る。KSP の API を AA に置き換えて書き直した。
//   検査の順序・エラーの文言・その後も処理を続けるところまで上流と同じにする。XD-12・14 が K と比べる）

/** 上流の KSPLogger.check。条件が偽なら error を出して先へ進む（上流は戻らない）。 */
internal class Log(
    val logger: CodegenLogger,
) {
    fun error(
        message: String,
        element: PsiElement? = null,
    ) = logger.error(message, element)

    inline fun check(
        condition: Boolean,
        element: PsiElement?,
        message: () -> String,
    ) {
        if (!condition) error(message(), element)
    }
}

private fun KaSymbolVisibility.toKModifier(): KModifier? =
    when (this) {
        KaSymbolVisibility.PUBLIC -> KModifier.PUBLIC
        KaSymbolVisibility.PROTECTED -> KModifier.PROTECTED
        KaSymbolVisibility.PRIVATE -> KModifier.PRIVATE
        KaSymbolVisibility.INTERNAL -> KModifier.INTERNAL
        else -> null
    }

private fun ClassName.withTypeArguments(arguments: List<TypeName>): TypeName = if (arguments.isEmpty()) this else parameterizedBy(arguments)

/** KSP の Origin の名前（エラーの文言に出る）。 */
private fun KaSession.originName(symbol: KaClassSymbol): String =
    when (symbol.origin) {
        KaSymbolOrigin.SOURCE -> "KOTLIN"
        KaSymbolOrigin.JAVA_SOURCE -> "JAVA"
        KaSymbolOrigin.LIBRARY -> if (symbol.hasMetadata()) "KOTLIN_LIB" else "JAVA_LIB"
        else -> "SYNTHETIC"
    }

private fun KaClassSymbol.hasMetadata(): Boolean = annotations.any { it.classId?.asFqNameString() == "kotlin.Metadata" }

/** 上流の `isKotlinClass`。 */
private fun KaSession.isKotlinClass(symbol: KaClassSymbol): Boolean =
    symbol.origin == KaSymbolOrigin.SOURCE || (symbol.origin == KaSymbolOrigin.LIBRARY && symbol.hasMetadata()) || symbol.hasMetadata()

/** 対象のクラスと、その継承の連なり（Any を除く、クラスだけ）。上流の AppliedType.superclasses。 */
private fun KaSession.superclasses(symbol: KaNamedClassSymbol): List<KaClassSymbol> {
    val result = LinkedHashSet<KaClassSymbol>()
    result += symbol
    val seen = HashSet<ClassId>()

    fun visit(type: org.jetbrains.kotlin.analysis.api.types.KaType) {
        val classType = type as? KaClassType ?: return
        val id = classType.classId
        if (!seen.add(id)) return
        val declaration = classType.symbol as? KaClassSymbol ?: return
        if (declaration.classKind == KaClassKind.CLASS &&
            id.asFqNameString() != "kotlin.Any" &&
            id.asFqNameString() != "java.lang.Object"
        ) {
            result += declaration
        }
        declaration.superTypes.forEach(::visit)
    }
    symbol.superTypes.forEach(::visit)
    return result.toList()
}

/** 対象のクラスが @JsonClass の対象にできるか確かめ、できれば TargetType を返す。できなければ null。 */
internal fun KaSession.targetType(
    psi: KtClassOrObject,
    symbol: KaNamedClassSymbol,
    log: Log,
): TargetType? {
    val name = symbol.classId?.asSingleFqName()?.asString()
    log.check(symbol.classKind != KaClassKind.ENUM_CLASS, psi) {
        "@JsonClass with 'generateAdapter = \"true\"' can't be applied to $name: code gen for enums is not supported or necessary"
    }
    log.check(symbol.classKind == KaClassKind.CLASS && symbol.origin == KaSymbolOrigin.SOURCE, psi) {
        "@JsonClass can't be applied to $name: must be a Kotlin class"
    }
    // 修飾子は KSP と同じく、ソースに書いたものを見る（interface は abstract に数えない）
    log.check(!psi.hasModifier(KtTokens.INNER_KEYWORD), psi) { "@JsonClass can't be applied to $name: must not be an inner class" }
    log.check(!psi.hasModifier(KtTokens.SEALED_KEYWORD), psi) { "@JsonClass can't be applied to $name: must not be sealed" }
    log.check(!psi.hasModifier(KtTokens.ABSTRACT_KEYWORD), psi) { "@JsonClass can't be applied to $name: must not be abstract" }
    log.check(symbol.classId?.isLocal != true, psi) { "@JsonClass can't be applied to $name: must not be local" }
    log.check(symbol.visibility == KaSymbolVisibility.PUBLIC || symbol.visibility == KaSymbolVisibility.INTERNAL, psi) {
        "@JsonClass can't be applied to $name: must be internal or public"
    }

    val classTypeParamsResolver = toTypeParameterResolver(symbol.typeParameters, sourceTypeHint = name.orEmpty())
    val typeVariables = symbol.typeParameters.map { toTypeVariableName(it, classTypeParamsResolver) }

    val constructor =
        primaryConstructor(psi, symbol, classTypeParamsResolver, log)
            ?: run {
                log.error("No primary constructor found on ${typeToString(symbol)}", psi)
                return null
            }
    if (constructor.visibility != KModifier.INTERNAL && constructor.visibility != KModifier.PUBLIC) {
        log.error("@JsonClass can't be applied to ${typeToString(symbol)}: primary constructor is not internal or public", psi)
        return null
    }

    val properties = mutableMapOf<String, TargetProperty>()
    for (superclass in superclasses(symbol)) {
        if (!isKotlinClass(superclass)) {
            log.error(
                """
                @JsonClass can't be applied to ${typeToString(
                    symbol,
                )}: supertype ${superclass.classId?.asSingleFqName()} is not a Kotlin type.
                Origin=${originName(superclass)}
                Annotations=${superclass.annotations.joinToString(
                    prefix = "[",
                    postfix = "]",
                ) {
                    it.classId
                        ?.shortClassName
                        ?.asString()
                        .orEmpty()
                }}
                """.trimIndent(),
                psi,
            )
            return null
        }
        val supertypeProperties =
            declaredProperties(
                constructor = constructor,
                original = symbol,
                declaration = superclass,
                resolver = toTypeParameterResolver((superclass as? KaNamedClassSymbol)?.typeParameters.orEmpty(), classTypeParamsResolver),
            )
        for ((propertyName, property) in supertypeProperties) properties.putIfAbsent(propertyName, property)
    }
    val visibility = symbol.visibility.toKModifier() ?: KModifier.PUBLIC
    // 囲んでいるクラスのどれかが internal なら、生成するアダプターも internal にそろえる
    val resolvedVisibility =
        if (visibility == KModifier.INTERNAL) {
            visibility
        } else {
            val forceInternal =
                generateSequence(psi as KtClassOrObject?) { it.parent?.let { parent -> (parent.parent as? KtClassOrObject) } }
                    .any { (it.symbol as? KaNamedClassSymbol)?.visibility == KaSymbolVisibility.INTERNAL }
            if (forceInternal) KModifier.INTERNAL else visibility
        }
    return TargetType(
        typeName = symbol.classId!!.toClassName().withTypeArguments(typeVariables),
        constructor = constructor,
        properties = properties,
        typeVariables = typeVariables,
        isDataClass = symbol.isData,
        visibility = resolvedVisibility,
    )
}

/** KSClassDeclaration.toString() 相当（エラーの文言に出る）。 */
private fun typeToString(symbol: KaNamedClassSymbol): String = symbol.name.asString()

@OptIn(KaExperimentalApi::class)
private fun KaSession.primaryConstructor(
    psi: KtClassOrObject,
    symbol: KaNamedClassSymbol,
    resolver: TypeParameterResolver,
    log: Log,
): TargetConstructor? {
    val primary: KaConstructorSymbol = symbol.declaredMemberScope.constructors.firstOrNull { it.isPrimary } ?: return null
    val parameters = LinkedHashMap<String, TargetParameter>()
    for ((index, parameter) in primary.valueParameters.withIndex()) {
        val name = parameter.name.asString()
        val typeReference = (parameter.psi as? KtParameter)?.typeReference
        parameters[name] =
            TargetParameter(
                name = name,
                index = index,
                type = if (typeReference != null) toTypeName(typeReference, resolver) else toTypeName(parameter.returnType, resolver),
                hasDefault = parameter.hasDefaultValue,
                qualifiers = qualifiersOf(parameter.annotations),
                jsonName = jsonNameOf(parameter.annotations),
            )
    }
    val signature =
        buildString {
            append("(")
            primary.valueParameters.forEach { append(jvmDescriptorOf(it.returnType)) }
            append(")V")
        }
    return TargetConstructor(
        parameters,
        // 書いていない（暗黙の）主コンストラクタは、KSP では常に使える扱い（sealed・object でも）
        constructorVisibility(psi, primary),
        signature,
    )
}

/** 主コンストラクタの可視性。ソースに書いていなければ、sealed のように既定が protected・private でも KSP は使える扱いにする。 */
private fun constructorVisibility(
    psi: KtClassOrObject,
    primary: KaConstructorSymbol,
): KModifier {
    val explicit = psi.primaryConstructor?.modifierList
    val written =
        listOf(KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD, KtTokens.INTERNAL_KEYWORD, KtTokens.PUBLIC_KEYWORD)
            .firstOrNull { explicit?.hasModifier(it) == true }
    return when (written) {
        KtTokens.PRIVATE_KEYWORD -> KModifier.PRIVATE
        KtTokens.PROTECTED_KEYWORD -> KModifier.PROTECTED
        KtTokens.INTERNAL_KEYWORD -> KModifier.INTERNAL
        KtTokens.PUBLIC_KEYWORD -> KModifier.PUBLIC
        else ->
            if (psi.primaryConstructor ==
                null
            ) {
                KModifier.PUBLIC
            } else {
                primary.visibility.toKModifier()?.takeIf { it != KModifier.PROTECTED } ?: KModifier.PUBLIC
            }
    }
}

private fun KaSession.jvmDescriptorOf(type: org.jetbrains.kotlin.analysis.api.types.KaType): String =
    with(this) { type.mapToJvmTypeDescriptor() }.let {
        when (it) {
            "Ljava.lang.Void;" -> "Ljava/lang/Void;"
            "Lkotlin/Unit;" -> "V"
            else -> it
        }
    }

private fun KaSession.qualifiersOf(annotations: Iterable<KaAnnotation>): Set<AnnotationSpec> =
    annotations.filter { isJsonQualifier(it) }.mapTo(mutableSetOf()) { toAnnotationSpec(it) }

private fun jsonArgument(
    annotations: Iterable<KaAnnotation>,
    argument: String,
): Any? =
    annotations
        .firstOrNull { it.classId == JSON_ID }
        ?.arguments
        ?.firstOrNull { it.name.asString() == argument }
        ?.expression
        ?.let { (it as? KaAnnotationValue.ConstantValue)?.value?.value }

private const val UNSET_NAME = "\u0000"

private fun jsonNameOf(annotations: Iterable<KaAnnotation>): String? =
    (jsonArgument(annotations, "name") as? String)?.takeUnless {
        it ==
            UNSET_NAME
    }

private fun jsonIgnoreOf(annotations: Iterable<KaAnnotation>): Boolean = jsonArgument(annotations, "ignore") as? Boolean ?: false

private fun KaSession.declaredProperties(
    constructor: TargetConstructor,
    original: KaNamedClassSymbol,
    declaration: KaClassSymbol,
    resolver: TypeParameterResolver,
): Map<String, TargetProperty> {
    val result = mutableMapOf<String, TargetProperty>()
    for (property in declaration.declaredMemberScope.callables.filterIsInstance<KaPropertySymbol>()) {
        val propertyAnnotations = allAnnotationsOf(declaration, property)
        val initialType = property.returnType
        val resolvedType =
            if (initialType is KaTypeParameterType) substituteInOriginal(original, declaration, initialType) ?: initialType else initialType
        val propertySpec =
            PropertySpec
                .builder(
                    name = property.name.asString(),
                    type = toTypeName(resolvedType, resolver).unwrapTypeAlias(),
                ).mutable(!property.isVal)
                .addAnnotations(propertyAnnotations.filter { isJsonQualifier(it) }.map { toAnnotationSpec(it) })
                .build()
        val propertyName = propertySpec.name
        val parameter = constructor.parameters[propertyName]
        val isTransient = propertyAnnotations.any { it.classId == TRANSIENT_ID }
        result[propertyName] =
            TargetProperty(
                propertySpec = propertySpec,
                parameter = parameter,
                visibility = property.visibility.toKModifier() ?: KModifier.PUBLIC,
                jsonName = parameter?.jsonName ?: jsonNameOf(propertyAnnotations) ?: propertyName,
                jsonIgnore = isTransient || parameter?.jsonIgnore == true || jsonIgnoreOf(propertyAnnotations),
            )
    }
    return result
}

/** プロパティに付いた注釈すべて。コンストラクタのパラメータに書いたもの、field・getter・setter に付けたものも含める（KSP の property.annotations に合わせる）。 */
private fun KaSession.allAnnotationsOf(
    declaration: KaClassSymbol,
    property: KaPropertySymbol,
): List<KaAnnotation> =
    buildList {
        addAll(property.annotations)
        // コンストラクタの val / var に付けた注釈（@Json(ignore = true) など）は、KSP ではプロパティ側にも見える
        val parameter =
            declaration.declaredMemberScope.constructors.firstOrNull { it.isPrimary }?.valueParameters?.firstOrNull {
                it.name ==
                    property.name
            }
        if (parameter != null &&
            (property as? org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol)?.isFromPrimaryConstructor == true
        ) {
            addAll(parameter.annotations)
        }
        property.backingFieldSymbol?.annotations?.let(::addAll)
        property.getter?.annotations?.let(::addAll)
        property.setter?.annotations?.let(::addAll)
    }

/** `class Sub : Base<String>` の `Base` の `T` 型のプロパティを、`Sub` から見た型（`String`）にする。 */
private fun KaSession.substituteInOriginal(
    original: KaNamedClassSymbol,
    declaration: KaClassSymbol,
    type: KaTypeParameterType,
): org.jetbrains.kotlin.analysis.api.types.KaType? {
    if (declaration == original) return null
    val supertype =
        original.defaultType.allSupertypes.firstOrNull { (it as? KaClassType)?.classId == declaration.classId } as? KaClassType
            ?: return null
    val index = (declaration as? KaNamedClassSymbol)?.typeParameters?.indexOfFirst { it.name == type.name } ?: return null
    if (index < 0) return null
    val argument =
        (supertype.typeArguments.getOrNull(index) as? org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance)?.type
            ?: return null
    // `T?` の T を `Person` に置き換えたら `Person?`（asMemberOf と同じ）
    return if (type.isMarkedNullable && !argument.isMarkedNullable) argument.withNullability(true) else argument
}
