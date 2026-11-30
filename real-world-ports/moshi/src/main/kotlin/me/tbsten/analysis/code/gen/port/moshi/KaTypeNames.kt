package me.tbsten.analysis.code.gen.port.moshi

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STAR
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.tags.TypeAliasTag
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaUsualClassType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.types.Variance

// 参考: square/kotlinpoet@2.2.0:kotlinpoet-ksp/src/main/kotlin/com/squareup/kotlinpoet/ksp/{KsTypes,TypeParameterResolver,KsClassDeclarations}.kt
//   （KotlinPoet の KSP 拡張が KSType から TypeName を作る規則を、AA の KaType で書き直した。Moshi の生成層はこの TypeName の形に依存する）

/** KotlinPoet の `TypeParameterResolver`（型引数の名前 → TypeVariableName）の AA 版。 */
internal class TypeParameterResolver(
    private val parent: TypeParameterResolver? = null,
    private val sourceTypeHint: String = "<unknown>",
) {
    val parametersMap = LinkedHashMap<String, TypeVariableName>()

    operator fun get(name: String): TypeVariableName =
        parametersMap[name]
            ?: parent?.get(name)
            ?: throw IllegalStateException(
                "No type argument found for $name! Analyzed $sourceTypeHint with known parameters ${parametersMap.keys}",
            )

    companion object {
        val EMPTY = TypeParameterResolver()
    }
}

internal fun ClassId.toClassName(): ClassName = ClassName(packageFqName.asString(), relativeClassName.pathSegments().map { it.asString() })

/** 型引数のリストから resolver を作る。先に名前だけの TypeVariableName を入れ、あとで bounds つきに置き換える（上流の `toTypeParameterResolver` と同じ）。 */
internal fun KaSession.toTypeParameterResolver(
    parameters: List<KaTypeParameterSymbol>,
    parent: TypeParameterResolver? = null,
    sourceTypeHint: String = "<unknown>",
): TypeParameterResolver {
    val resolver = TypeParameterResolver(parent, sourceTypeHint)
    for (p in parameters) resolver.parametersMap[p.name.asString()] = TypeVariableName(p.name.asString())
    for (p in parameters) resolver.parametersMap[p.name.asString()] = toTypeVariableName(p, resolver)
    return resolver
}

internal fun KaSession.toTypeVariableName(
    parameter: KaTypeParameterSymbol,
    resolver: TypeParameterResolver,
): TypeVariableName {
    val bounds =
        parameter.upperBounds
            // 宣言に書いた上限だけ（上限が無いときの暗黙の `Any?` は KSP の bounds に入らない）
            .filterNot { it.isMarkedNullable && (it as? KaClassType)?.classId?.asFqNameString() == "kotlin.Any" }
            .map { toTypeName(it, resolver) }
    val variance =
        when (parameter.variance) {
            Variance.OUT_VARIANCE -> KModifier.OUT
            Variance.IN_VARIANCE -> KModifier.IN
            else -> null
        }
    return TypeVariableName(parameter.name.asString(), bounds = bounds, variance = variance)
}

/** KSType.toTypeName（意味から作る方。型引数の中の関数型は `Function1<…>` のクラスになる）。 */
internal fun KaSession.toTypeName(
    rawType: KaType,
    resolver: TypeParameterResolver,
): TypeName {
    val type = if (rawType is KaFlexibleType) rawType.lowerBound else rawType
    val abbreviation = (type as? KaUsualClassType)?.abbreviation
    // 型の別名は、別名を書いた側の `?` だけを見る（KSP の KSType.isMarkedNullable）。`typealias A = Int?` を `A` と書いても null 許容にならない
    val nullable = if (abbreviation != null) abbreviation.isMarkedNullable else type.isMarkedNullable
    val name: TypeName =
        when {
            abbreviation != null -> aliasTypeName(abbreviation, type as KaClassType, resolver)
            type is KaTypeParameterType -> resolver[type.name.asString()]
            type is KaClassType -> plainClassTypeName(type, resolver)
            else -> error("Unsupported type: $type")
        }
    return name.copy(nullable = nullable)
}

private fun KaSession.toTypeName(
    projection: KaTypeProjection,
    resolver: TypeParameterResolver,
): TypeName =
    when (projection) {
        is KaStarTypeProjection -> STAR
        is KaTypeArgumentWithVariance ->
            when (projection.variance) {
                Variance.OUT_VARIANCE -> WildcardTypeName.producerOf(toTypeName(projection.type, resolver))
                Variance.IN_VARIANCE -> WildcardTypeName.consumerOf(toTypeName(projection.type, resolver))
                else -> toTypeName(projection.type, resolver)
            }
    }

/** typealias は alias の ClassName に、展開した型を `TypeAliasTag` で持たせる（上流の `unwrapTypeAlias` が使う）。 */
private fun KaSession.aliasTypeName(
    abbreviation: KaUsualClassType,
    expanded: KaClassType,
    resolver: TypeParameterResolver,
): TypeName {
    val aliasName = abbreviation.classId.toClassName()
    val aliasArguments = abbreviation.typeArguments.map { toTypeName(it, resolver) }
    val aliasType = if (aliasArguments.isEmpty()) aliasName else aliasName.parameterizedBy(aliasArguments)
    val abbreviated = plainClassTypeName(expanded, resolver).copy(nullable = abbreviation.isMarkedNullable)
    return aliasType.copy(nullable = false, tags = mapOf(TypeAliasTag::class to TypeAliasTag(abbreviated)))
}

private fun KaSession.plainClassTypeName(
    type: KaClassType,
    resolver: TypeParameterResolver,
): TypeName {
    val className = type.classId.toClassName()
    val arguments = type.typeArguments.map { toTypeName(it, resolver) }
    return if (arguments.isEmpty()) className else className.parameterizedBy(arguments)
}

/**
 * KSTypeReference.toTypeName: 書いた型が関数型（`(A) -> B`）なら LambdaTypeName、そうでなければ [toTypeName]。
 * 型の別名の先が関数型でも Lambda にはしない（上流と同じ）。
 */
internal fun KaSession.toTypeName(
    reference: KtTypeReference,
    resolver: TypeParameterResolver,
): TypeName {
    val type = reference.type
    var element = reference.typeElement
    var wrappedNullable = false
    while (element is KtNullableType) {
        wrappedNullable = true
        element = element.innerType
    }
    val isAlias = (type as? KaUsualClassType)?.abbreviation != null
    if (element is KtFunctionType && !isAlias) {
        val receiver = element.receiverTypeReference?.let { toTypeName(it, resolver) }
        val parameters = element.parameters.map { ParameterSpec.unnamed(toTypeName(it.typeReference!!, resolver)) }
        val returnType = toTypeName(element.returnTypeReference!!, resolver)
        return LambdaTypeName
            .get(receiver = receiver, parameters = parameters, returnType = returnType)
            .copy(nullable = type.isMarkedNullable || wrappedNullable, suspending = (type as? KaFunctionType)?.isSuspend == true)
    }
    return toTypeName(type, resolver)
}
