@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package me.tbsten.analysis.code.gen.port.cream.ks

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.analysis.api.types.KaTypeProjection
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.types.Variance as KaVariance

// 型・型参照・アノテーションの KSP 形の実装（ADR-105）。KSP2 の挙動（typealias は別名のまま宣言になる、引数の既定値が arguments に入る）に合わせてある。

internal class KsTypeRef(
    private val env: KsEnv,
    private val kaType: KaType,
    override val parent: KSNode?,
    override val psi: PsiElement?,
    private val index: Int = -1,
) : KSTypeReference {
    override val containingFile: KSFile? get() = parent?.containingFile
    override val annotations: Sequence<KSAnnotation> get() = emptySequence()

    override fun resolve(): KSType = KsType(env, kaType)

    override fun toString(): String = resolve().toString()
}

internal class KsErrorDeclaration(
    private val name: String,
) : KSDeclaration {
    override val simpleName: KSName get() = KsName(name)
    override val qualifiedName: KSName? get() = null
    override val packageName: KSName get() = KsName("")
    override val modifiers: Set<Modifier> get() = emptySet()
    override val parentDeclaration: KSDeclaration? get() = null
    override val typeParameters: List<KSTypeParameter> get() = emptyList()
    override val docString: String? get() = null
    override val annotations: Sequence<KSAnnotation> get() = emptySequence()
    override val parent: KSNode? get() = null
    override val psi: PsiElement? get() = null
    override val containingFile: KSFile? get() = null
}

internal class KsType(
    private val env: KsEnv,
    val kaType: KaType,
) : KSType {
    override val declaration: KSDeclaration by lazy {
        env.ka { declarationOfType(kaType.abbreviation ?: kaType) }
    }

    private fun KaSession.declarationOfType(type: KaType): KSDeclaration =
        when (type) {
            is KaClassType ->
                when (val symbol = type.symbol) {
                    is KaTypeAliasSymbol -> env.typeAlias(symbol)
                    is KaClassSymbol -> env.cls(symbol)
                    else -> KsErrorDeclaration(type.toString())
                }
            is KaTypeParameterType -> env.typeParameter(type.symbol)
            is KaFlexibleType -> declarationOfType(type.lowerBound)
            is KaDefinitelyNotNullType -> declarationOfType(type.original)
            else -> KsErrorDeclaration(type.toString())
        }

    override val arguments: List<KSTypeArgument> by lazy {
        env.ka {
            val base = if (kaType is KaFlexibleType) kaType.upperBound else kaType
            (base as? KaClassType)?.typeArguments?.map { KsTypeArgument(env, it) }.orEmpty()
        }
    }

    override val nullability: Nullability
        get() =
            env.ka {
                when {
                    kaType is KaFlexibleType &&
                        !kaType.lowerBound.isMarkedNullable &&
                        kaType.upperBound.isMarkedNullable -> Nullability.PLATFORM
                    kaType.isMarkedNullable -> Nullability.NULLABLE
                    else -> Nullability.NOT_NULL
                }
            }

    override val isMarkedNullable: Boolean get() = env.ka { kaType.isMarkedNullable }

    override val isError: Boolean get() =
        env.ka {
            kaType is KaErrorType ||
                (kaType.expandedSymbol == null && kaType !is KaTypeParameterType)
        }

    override fun isAssignableFrom(that: KSType): Boolean {
        if (isError || that.isError) return false
        val thatType = (that as KsType).kaType
        return env.ka {
            if (thatType is KaFlexibleType) {
                thatType.upperBound.isSubtypeOf(kaType) || thatType.lowerBound.isSubtypeOf(kaType)
            } else {
                thatType.isSubtypeOf(kaType)
            }
        }
    }

    override fun makeNullable(): KSType = KsType(env, env.ka { kaType.withNullability(true) })

    override fun makeNotNullable(): KSType = KsType(env, env.ka { kaType.withNullability(false) })

    @OptIn(KaExperimentalApi::class)
    override fun starProjection(): KSType =
        env.ka {
            val symbol = (kaType as? KaClassType)?.symbol
            if (symbol == null) {
                this@KsType
            } else {
                KsType(
                    env,
                    buildClassType(symbol) {
                        repeat((kaType as KaClassType).typeArguments.size) { argument(buildStarTypeProjection()) }
                        isMarkedNullable = kaType.isMarkedNullable
                    },
                )
            }
        }

    override fun equals(other: Any?): Boolean = other is KsType && env.ka { kaType.semanticallyEquals(other.kaType) }

    override fun hashCode(): Int = env.ka { kaType.fullyExpandedType.hashCode() }

    override fun toString(): String = env.ka { kaType.toString() }

    companion object {
        @OptIn(KaExperimentalApi::class)
        fun starProjectedOf(
            env: KsEnv,
            symbol: KaClassSymbol,
        ): KSType =
            env.ka {
                KsType(
                    env,
                    buildClassType(symbol) {
                        var current: KaClassSymbol? = symbol
                        while (current != null) {
                            repeat(current.typeParameters.size) { argument(buildStarTypeProjection()) }
                            val named = current as? org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
                            current =
                                if (named?.isInner == true) {
                                    current.containingDeclaration as? KaClassSymbol
                                } else {
                                    null
                                }
                        }
                    },
                )
            }

        @OptIn(KaExperimentalApi::class)
        fun of(
            env: KsEnv,
            symbol: KaClassSymbol,
            typeArguments: List<KSTypeArgument>,
        ): KSType =
            env.ka {
                KsType(
                    env,
                    buildClassType(symbol) {
                        if (typeArguments.isEmpty()) {
                            symbol.typeParameters.forEach { argument(buildTypeParameterType(it)) }
                        } else {
                            typeArguments.forEach { arg ->
                                val t = (arg.type?.resolve() as? KsType)?.kaType
                                if (t == null) {
                                    argument(buildStarTypeProjection())
                                } else {
                                    argument(
                                        t,
                                        when (arg.variance) {
                                            Variance.COVARIANT -> KaVariance.OUT_VARIANCE
                                            Variance.CONTRAVARIANT -> KaVariance.IN_VARIANCE
                                            else -> KaVariance.INVARIANT
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
            }
    }
}

internal class KsTypeArgument(
    private val env: KsEnv,
    private val projection: KaTypeProjection,
) : KSTypeArgument {
    override val parent: KSNode? get() = null
    override val psi: PsiElement? get() = null
    override val containingFile: KSFile? get() = null
    override val annotations: Sequence<KSAnnotation> get() = emptySequence()

    override val variance: Variance
        get() =
            when (projection) {
                is KaStarTypeProjection -> Variance.STAR
                is KaTypeArgumentWithVariance ->
                    when (projection.variance) {
                        KaVariance.INVARIANT -> Variance.INVARIANT
                        KaVariance.IN_VARIANCE -> Variance.CONTRAVARIANT
                        KaVariance.OUT_VARIANCE -> Variance.COVARIANT
                    }
            }

    override val type: KSTypeReference? by lazy {
        (projection as? KaTypeArgumentWithVariance)?.let { KsTypeRef(env, it.type, this, null) }
    }
}

// ---- アノテーション ----

internal class KsAnnotation(
    private val env: KsEnv,
    private val kaAnnotation: KaAnnotation?,
    private val classFqName: String,
    private val entry: KtAnnotationEntry?,
    override val parent: KSNode?,
    private val syntheticArguments: List<KSValueArgument>? = null,
) : KSAnnotation {
    override val psi: PsiElement? get() = entry ?: kaAnnotation?.psi
    override val containingFile: KSFile? get() = parent?.containingFile

    override val annotationType: KSTypeReference by lazy {
        val classId =
            kaAnnotation?.classId ?: org.jetbrains.kotlin.name.ClassId
                .topLevel(
                    org.jetbrains.kotlin.name
                        .FqName(classFqName),
                )
        val type =
            env.ka {
                classId?.let { findClass(it) }?.let { buildClassType(it) }
            }
        if (type != null) {
            KsTypeRef(env, type, this, null)
        } else {
            KsUnresolvedTypeRef(classFqName)
        }
    }

    override val shortName: KSName get() = KsName(entry?.shortName?.asString() ?: classFqName.substringAfterLast('.'))

    override val arguments: List<KSValueArgument> by lazy {
        if (syntheticArguments != null) return@lazy syntheticArguments
        val present =
            kaAnnotation
                ?.arguments
                .orEmpty()
                .map { KsValueArgument(it.name.asString(), valueOf(it.expression), this) }
        val defaults =
            CreamAnnotationDefaults
                .of(classFqName)
                .filter { (name, _) -> present.none { it.name?.asString() == name } }
                .map { (name, value) -> KsValueArgument(name, value(env, this), this) }
        present + defaults
    }

    private fun valueOf(value: KaAnnotationValue): Any? =
        when (value) {
            is KaAnnotationValue.ArrayValue -> value.values.map { valueOf(it) }
            is KaAnnotationValue.NestedAnnotationValue ->
                KsAnnotation(
                    env,
                    value.annotation,
                    value.annotation.classId
                        ?.asFqNameString()
                        .orEmpty(),
                    null,
                    this,
                )
            is KaAnnotationValue.EnumEntryValue ->
                KSEnumEntryValue(
                    value.callableId
                        ?.callableName
                        ?.asString()
                        .orEmpty(),
                    value.callableId
                        ?.classId
                        ?.asFqNameString()
                        .orEmpty(),
                )
            is KaAnnotationValue.ClassLiteralValue -> KsType(env, value.type)
            is KaAnnotationValue.ConstantValue -> value.value.value
            is KaAnnotationValue.UnsupportedValue -> null
        }

    override fun toString(): String = "@$classFqName"
}

internal class KsUnresolvedTypeRef(
    private val fqName: String,
) : KSTypeReference {
    override val parent: KSNode? get() = null
    override val psi: PsiElement? get() = null
    override val containingFile: KSFile? get() = null
    override val annotations: Sequence<KSAnnotation> get() = emptySequence()

    override fun resolve(): KSType = KsErrorType(fqName)
}

internal class KsErrorType(
    private val name: String,
) : KSType {
    override val declaration: KSDeclaration get() = KsErrorDeclaration(name)
    override val arguments: List<KSTypeArgument> get() = emptyList()
    override val nullability: Nullability get() = Nullability.NOT_NULL
    override val isMarkedNullable: Boolean get() = false
    override val isError: Boolean get() = true

    override fun isAssignableFrom(that: KSType): Boolean = false

    override fun makeNullable(): KSType = this

    override fun makeNotNullable(): KSType = this

    override fun starProjection(): KSType = this

    override fun toString(): String = "<ERROR TYPE: $name>"
}

internal class KsValueArgument(
    name: String?,
    override val value: Any?,
    override val parent: KSNode?,
) : KSValueArgument {
    override val name: KSName? = name?.let(::KsName)
    override val psi: PsiElement? get() = null
    override val containingFile: KSFile? get() = parent?.containingFile

    override fun toString(): String = "${name ?: ""}:$value"
}

/**
 * [declaration] のアノテーション。ソースの宣言は PSI の書かれた順（use-site target 付きは除く）、ライブラリの宣言は AA の順。
 * KSP2 と同じく、AA が対応づけられなかった PSI の注釈は落とす。
 */
internal fun ksAnnotationsOf(
    env: KsEnv,
    symbol: org.jetbrains.kotlin.analysis.api.symbols.KaSymbol,
    psi: KtAnnotated?,
    parent: KSNode?,
): Sequence<KSAnnotation> {
    val candidates = env.ka { (symbol as? org.jetbrains.kotlin.analysis.api.annotations.KaAnnotated)?.annotations?.toList().orEmpty() }
    if (candidates.isEmpty()) return emptySequence()
    if (psi == null || symbol.origin != org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin.SOURCE) {
        return candidates.map { KsAnnotation(env, it, it.classId?.asFqNameString().orEmpty(), null, parent) as KSAnnotation }.asSequence()
    }
    return psi.annotationEntries
        .filter { it.useSiteTarget == null }
        .mapNotNull { entry ->
            val ka = candidates.firstOrNull { it.psi == entry } ?: return@mapNotNull null
            KsAnnotation(env, ka, ka.classId?.asFqNameString().orEmpty(), entry, parent) as KSAnnotation
        }.asSequence()
}

@Suppress("unused")
private fun unusedImports(
    a: KaDeclarationSymbol?,
    b: KaTypeParameterSymbol?,
) = Unit
