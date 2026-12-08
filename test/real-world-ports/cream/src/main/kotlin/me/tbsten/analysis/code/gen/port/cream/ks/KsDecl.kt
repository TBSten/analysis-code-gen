@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package me.tbsten.analysis.code.gen.port.cream.ks

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtModifierList
import org.jetbrains.kotlin.psi.KtModifierListOwner
import org.jetbrains.kotlin.types.Variance as KaVariance

// KSP の KSDeclaration などを AA のシンボルで実装する（ADR-105）。
// 参考: KSP2 の挙動（ソースの宣言の modifiers は PSI の明示された修飾子だけ、ライブラリの宣言はシンボルから）に合わせてある。

internal enum class Origin { SOURCE, LIBRARY, SYNTHETIC }

internal abstract class KsDeclarationBase(
    val env: KsEnv,
    val declarationSymbol: KaDeclarationSymbol,
) : KSDeclaration {
    override val psi: PsiElement? get() = declarationSymbol.psi

    val origin: Origin by lazy {
        when (declarationSymbol.origin) {
            KaSymbolOrigin.SOURCE -> Origin.SOURCE
            KaSymbolOrigin.LIBRARY, KaSymbolOrigin.JAVA_LIBRARY -> Origin.LIBRARY
            else -> Origin.SYNTHETIC
        }
    }

    override val containingFile: KSFile? by lazy {
        if (origin == Origin.SOURCE) (psi as? KtElement)?.containingKtFile?.let(env::file) else null
    }

    override val simpleName: KSName by lazy { KsName((declarationSymbol as? KaNamedSymbol)?.name?.asString() ?: "") }

    override val packageName: KSName by lazy {
        containingFile?.packageName
            ?: KsName(
                (declarationSymbol as? org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol)?.classId?.packageFqName?.asString()
                    ?: (declarationSymbol as? KaCallableSymbol)?.callableId?.packageName?.asString()
                    ?: parentDeclaration?.packageName?.asString()
                    ?: "",
            )
    }

    override val modifiers: Set<Modifier> by lazy {
        if (origin == Origin.SOURCE) {
            (psi as? KtModifierListOwner)?.modifierList.toKsModifiers()
        } else {
            symbolModifiers()
        }
    }

    protected abstract fun symbolModifiers(): Set<Modifier>

    override val parent: KSNode? get() = parentDeclaration ?: containingFile

    override val parentDeclaration: KSDeclaration? by lazy {
        env
            .ka { declarationSymbol.containingDeclaration }
            ?.let { it as? KaDeclarationSymbol }
            ?.let(env::declaration)
    }

    override val typeParameters: List<KSTypeParameter> by lazy {
        env.ka { declarationSymbol.typeParameters }.map(env::typeParameter)
    }

    override val docString: String? get() = null

    override val annotations: Sequence<KSAnnotation> by lazy { ksAnnotationsOf(env, declarationSymbol, psi as? KtAnnotated, this) }

    override fun toString(): String = simpleName.asString()

    override fun equals(other: Any?): Boolean = other is KsDeclarationBase && other.declarationSymbol == declarationSymbol

    override fun hashCode(): Int = declarationSymbol.hashCode()
}

internal class KsClass(
    env: KsEnv,
    val symbol: KaClassSymbol,
) : KsDeclarationBase(env, symbol),
    KSClassDeclaration {
    override val qualifiedName: KSName? get() = symbol.classId?.asFqNameString()?.let(::KsName)

    override val simpleName: KSName
        get() = KsName((symbol as? KaNamedClassSymbol)?.name?.asString() ?: symbol.classId?.shortClassName?.asString() ?: "")

    override val classKind: ClassKind by lazy {
        when (symbol.classKind) {
            KaClassKind.CLASS -> ClassKind.CLASS
            KaClassKind.ENUM_CLASS -> ClassKind.ENUM_CLASS
            KaClassKind.ANNOTATION_CLASS -> ClassKind.ANNOTATION_CLASS
            KaClassKind.INTERFACE -> ClassKind.INTERFACE
            KaClassKind.COMPANION_OBJECT, KaClassKind.ANONYMOUS_OBJECT, KaClassKind.OBJECT -> ClassKind.OBJECT
        }
    }

    override val isCompanionObject: Boolean get() = symbol.classKind == KaClassKind.COMPANION_OBJECT

    override val primaryConstructor: KSFunctionDeclaration? by lazy {
        env.ka { symbol.memberScope.constructors.singleOrNull { it.isPrimary } }?.let { env.function(it) }
    }

    override val superTypes: Sequence<KSTypeReference> by lazy {
        env.ka { symbol.superTypes }.mapIndexed { index, type -> KsTypeRef(env, type, this, null, index) }.asSequence()
    }

    override val declarations: Sequence<KSDeclaration> by lazy {
        env
            .ka {
                (symbol.declaredMemberScope.declarations + symbol.staticDeclaredMemberScope.declarations).distinct().toList()
            }.mapNotNull { env.declaration(it) }
            .asSequence()
    }

    override fun getSealedSubclasses(): Sequence<KSClassDeclaration> {
        if (!modifiers.contains(Modifier.SEALED)) return emptySequence()
        return env
            .ka { (symbol as? KaNamedClassSymbol)?.sealedClassInheritors.orEmpty() }
            .map { env.cls(it) }
            .asSequence()
    }

    @OptIn(KaExperimentalApi::class)
    override fun getAllProperties(): Sequence<KSPropertyDeclaration> =
        env
            .ka {
                symbol.memberScope
                    .callables { true }
                    .filter {
                        it.isVisibleInClass(symbol) ||
                            it.containingDeclaration == symbol ||
                            it.psi?.let { p -> p == symbol.psi } == true
                    }.filterIsInstance<KaPropertySymbol>()
                    .toList()
            }.map { env.property(it) }
            .asSequence()

    override fun getAllFunctions(): Sequence<KSFunctionDeclaration> =
        env
            .ka {
                symbol.memberScope
                    .callables { true }
                    .filterIsInstance<KaFunctionSymbol>()
                    .toList()
            }.map { env.function(it) }
            .asSequence()

    override fun asStarProjectedType(): KSType = env.ka { KsType.starProjectedOf(env, symbol) }

    override fun asType(typeArguments: List<KSTypeArgument>): KSType = env.ka { KsType.of(env, symbol, typeArguments) }

    override fun symbolModifiers(): Set<Modifier> {
        val result = mutableSetOf<Modifier>()
        if (symbol is KaNamedClassSymbol) {
            result.add(symbol.modality.toKsModifier())
            if (symbol.visibility != KaSymbolVisibility.PACKAGE_PRIVATE) result.add(symbol.visibility.toKsModifier())
            if (symbol.isFun) result.add(Modifier.FUN)
            if (symbol.isInline) result.add(Modifier.INLINE)
            if (symbol.isData) result.add(Modifier.DATA)
            if (symbol.isInner) result.add(Modifier.INNER)
        }
        if (symbol.classKind == KaClassKind.ENUM_CLASS) result.add(Modifier.ENUM)
        return result
    }
}

internal class KsFunction(
    env: KsEnv,
    val symbol: KaFunctionSymbol,
) : KsDeclarationBase(env, symbol),
    KSFunctionDeclaration {
    override val isConstructor: Boolean get() = symbol is KaConstructorSymbol

    override val qualifiedName: KSName?
        get() =
            if (isConstructor) {
                null
            } else {
                (symbol as? KaNamedFunctionSymbol)
                    ?.callableId
                    ?.asSingleFqName()
                    ?.asString()
                    ?.let(::KsName)
            }

    override val simpleName: KSName
        get() = KsName(if (isConstructor) "<init>" else (symbol as? KaNamedFunctionSymbol)?.name?.asString() ?: "")

    override val parameters: List<KSValueParameter> by lazy {
        env.ka { symbol.valueParameters }.map { env.parameter(it, this) }
    }

    override val returnType: KSTypeReference? by lazy { env.ka { symbol.returnType }.let { KsTypeRef(env, it, this, null) } }

    override fun symbolModifiers(): Set<Modifier> {
        val result = mutableSetOf<Modifier>()
        result.add(symbol.visibility.toKsModifier())
        if (symbol is KaNamedFunctionSymbol) {
            result.add(symbol.modality.toKsModifier())
        }
        return result
    }
}

internal class KsProperty(
    env: KsEnv,
    val symbol: KaPropertySymbol,
) : KsDeclarationBase(env, symbol),
    KSPropertyDeclaration {
    override val qualifiedName: KSName? by lazy {
        val id = symbol.callableId
        val parent = parentDeclaration
        when {
            id == null -> null
            parent is KSClassDeclaration -> parent.qualifiedName?.let { KsName("${it.asString()}.${symbol.name.asString()}") }
            else -> KsName(id.asSingleFqName().asString())
        }
    }

    override val simpleName: KSName get() = KsName(symbol.name.asString())

    override val type: KSTypeReference by lazy {
        val ktType = env.ka { symbol.returnType }
        KsTypeRef(env, ktType, this, null)
    }

    override val isMutable: Boolean get() = !symbol.isVal

    override val extensionReceiver: KSTypeReference? by lazy {
        symbol.receiverParameter?.let { KsTypeRef(env, it.returnType, this, null) }
    }

    /** getter / setter のどちらにも本体が無い（インターフェースのプロパティが abstract かどうかに使う）。 */
    fun hasNoAccessorBody(): Boolean = env.ka { symbol.getter?.hasBody != true && symbol.setter?.hasBody != true }

    override fun symbolModifiers(): Set<Modifier> {
        val result = mutableSetOf<Modifier>()
        result.add(symbol.modality.toKsModifier())
        if (symbol.visibility != KaSymbolVisibility.PACKAGE_PRIVATE) result.add(symbol.visibility.toKsModifier())
        return result
    }
}

internal class KsValueParameter(
    val env: KsEnv,
    val symbol: KaValueParameterSymbol,
    override val parent: KSNode?,
) : KSValueParameter {
    override val psi: PsiElement? get() = symbol.psi
    override val containingFile: KSFile? get() = parent?.containingFile
    override val name: KSName? get() = KsName(symbol.name.asString())
    override val type: KSTypeReference by lazy { KsTypeRef(env, symbol.returnType, this, null) }
    override val isVararg: Boolean get() = symbol.isVararg
    override val hasDefault: Boolean get() = symbol.hasDefaultValue
    override val annotations: Sequence<KSAnnotation> by lazy { ksAnnotationsOf(env, symbol, psi as? KtAnnotated, this) }

    override fun equals(other: Any?): Boolean = other is KsValueParameter && other.symbol == symbol

    override fun hashCode(): Int = symbol.hashCode()

    override fun toString(): String = name?.asString().orEmpty()
}

internal class KsTypeAlias(
    env: KsEnv,
    val symbol: KaTypeAliasSymbol,
) : KsDeclarationBase(env, symbol),
    KSTypeAlias {
    override val qualifiedName: KSName? get() = symbol.classId?.asFqNameString()?.let(::KsName)
    override val simpleName: KSName get() = KsName(symbol.name.asString())
    override val name: KSName get() = simpleName
    override val type: KSTypeReference by lazy { KsTypeRef(env, symbol.expandedType, this, null) }

    override fun symbolModifiers(): Set<Modifier> = setOf(symbol.visibility.toKsModifier())
}

internal class KsTypeParameter(
    env: KsEnv,
    val symbol: KaTypeParameterSymbol,
) : KsDeclarationBase(env, symbol),
    KSTypeParameter {
    override val qualifiedName: KSName? get() = null
    override val simpleName: KSName get() = KsName(symbol.name.asString())
    override val name: KSName get() = simpleName
    override val bounds: Sequence<KSTypeReference> by lazy {
        // KSP2 は上限を書いていない型パラメータの上限を `Any?` として返す（AA は空のリスト）
        env
            .ka {
                symbol.upperBounds.ifEmpty { listOf(builtinTypes.nullableAny) }
            }.map { KsTypeRef(env, it, this, null) as KSTypeReference }
            .asSequence()
    }
    override val variance: Variance
        get() =
            when (symbol.variance) {
                KaVariance.INVARIANT -> Variance.INVARIANT
                KaVariance.IN_VARIANCE -> Variance.CONTRAVARIANT
                KaVariance.OUT_VARIANCE -> Variance.COVARIANT
            }
    override val isReified: Boolean get() = symbol.isReified
    override val typeParameters: List<KSTypeParameter> get() = emptyList()
    override val parentDeclaration: KSDeclaration? get() = null

    override fun symbolModifiers(): Set<Modifier> = emptySet()
}

internal fun KaSymbolVisibility.toKsModifier(): Modifier =
    when (this) {
        KaSymbolVisibility.PUBLIC -> Modifier.PUBLIC
        KaSymbolVisibility.PRIVATE -> Modifier.PRIVATE
        KaSymbolVisibility.INTERNAL -> Modifier.INTERNAL
        KaSymbolVisibility.PROTECTED, KaSymbolVisibility.PACKAGE_PROTECTED -> Modifier.PROTECTED
        else -> Modifier.PUBLIC
    }

internal fun KaSymbolModality.toKsModifier(): Modifier =
    when (this) {
        KaSymbolModality.FINAL -> Modifier.FINAL
        KaSymbolModality.ABSTRACT -> Modifier.ABSTRACT
        KaSymbolModality.OPEN -> Modifier.OPEN
        KaSymbolModality.SEALED -> Modifier.SEALED
    }

private val psiModifiers =
    mapOf(
        KtTokens.PUBLIC_KEYWORD to Modifier.PUBLIC,
        KtTokens.PRIVATE_KEYWORD to Modifier.PRIVATE,
        KtTokens.INTERNAL_KEYWORD to Modifier.INTERNAL,
        KtTokens.PROTECTED_KEYWORD to Modifier.PROTECTED,
        KtTokens.OVERRIDE_KEYWORD to Modifier.OVERRIDE,
        KtTokens.LATEINIT_KEYWORD to Modifier.LATEINIT,
        KtTokens.ENUM_KEYWORD to Modifier.ENUM,
        KtTokens.SEALED_KEYWORD to Modifier.SEALED,
        KtTokens.ANNOTATION_KEYWORD to Modifier.ANNOTATION,
        KtTokens.DATA_KEYWORD to Modifier.DATA,
        KtTokens.INNER_KEYWORD to Modifier.INNER,
        KtTokens.FUN_KEYWORD to Modifier.FUN,
        KtTokens.VALUE_KEYWORD to Modifier.VALUE,
        KtTokens.INLINE_KEYWORD to Modifier.INLINE,
        KtTokens.ABSTRACT_KEYWORD to Modifier.ABSTRACT,
        KtTokens.FINAL_KEYWORD to Modifier.FINAL,
        KtTokens.OPEN_KEYWORD to Modifier.OPEN,
        KtTokens.VARARG_KEYWORD to Modifier.VARARG,
        KtTokens.COMPANION_KEYWORD to Modifier.COMPANION,
        KtTokens.EXPECT_KEYWORD to Modifier.EXPECT,
        KtTokens.ACTUAL_KEYWORD to Modifier.ACTUAL,
    )

internal fun KtModifierList?.toKsModifiers(): Set<Modifier> =
    if (this == null) emptySet() else psiModifiers.filterKeys { hasModifier(it) }.values.toSet()
