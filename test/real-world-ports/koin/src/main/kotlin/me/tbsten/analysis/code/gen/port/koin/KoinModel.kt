package me.tbsten.analysis.code.gen.port.koin

import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol

// 参考: KSP の KSDeclaration・KSType・KSAnnotation・KSValueParameter・KSClassDeclaration・KSFunctionDeclaration
//   上流（koin-ksp-compiler）の移植コードは KSP のこれらの型で書かれている。AA にそのまま置き換えられる型は無いので、
//   移植コードが読む範囲（名前・型・注釈の引数・親・expect/actual）だけを持つ型を、AA の読み取り（KoinResolver）で作る

/** KSP の `Visibility`。 */
internal enum class Visibility { PUBLIC, PRIVATE, PROTECTED, INTERNAL, LOCAL, JAVA_PACKAGE }

/** KSP の `KSDeclaration`（クラス・型エイリアス・型パラメータ・関数・プロパティ）。 */
internal class KoinDeclaration(
    val packageName: String,
    val simpleName: String,
    val qualifiedName: String?,
    val parentDeclaration: KoinDeclaration? = null,
    val isExpect: Boolean = false,
    val isActual: Boolean = false,
    /** `object` 宣言か（KSP の `classKind == ClassKind.OBJECT`）。 */
    val isObject: Boolean = false,
) {
    // KSP の KSDeclaration.toString() は simpleName
    override fun toString(): String = simpleName

    // ⭐️ 同じ宣言は同じ値: groupBy { scope } で同じ scope が 1 ブロックになる
    // KSP の KSClassDeclaration は同じシンボルなら同じ実体（等価）。AA の読み取りは毎回作り直すので、名前と親で比べる
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is KoinDeclaration &&
                    packageName == other.packageName &&
                    simpleName == other.simpleName &&
                    qualifiedName == other.qualifiedName &&
                    parentDeclaration == other.parentDeclaration
            )

    override fun hashCode(): Int {
        var result = packageName.hashCode()
        result = 31 * result + simpleName.hashCode()
        result = 31 * result + (qualifiedName?.hashCode() ?: 0)
        result = 31 * result + (parentDeclaration?.hashCode() ?: 0)
        return result
    }
}

internal class KoinTypeArgument(
    val type: KoinType?,
)

/** KSP の `KSType`。 */
internal class KoinType(
    val declaration: KoinDeclaration,
    val arguments: List<KoinTypeArgument> = emptyList(),
    val isMarkedNullable: Boolean = false,
) {
    override fun toString(): String =
        buildString {
            append(declaration.simpleName)
            if (arguments.isNotEmpty()) append(arguments.joinToString(", ", "<", ">") { it.type?.toString() ?: "*" })
            if (isMarkedNullable) append("?")
        }
}

/** KSP の `KSValueArgument`。[value] は String・Boolean・数値・[KoinType]（`X::class`）・`ArrayList`（配列）・[KoinAnnotation] のどれか。 */
internal class KoinArgument(
    val name: String?,
    val value: Any?,
)

/**
 * KSP の `KSAnnotation`。
 * [annotationTypeAnnotationNames] は注釈クラス自身に付いた注釈の短い名前（`isCustomQualifierAnnotation` が読む）。
 */
internal class KoinAnnotation(
    val shortName: String,
    val qualifiedName: String?,
    val arguments: List<KoinArgument>,
    /** 注釈が付いている宣言（KSP の `KSAnnotation.parent`）。 */
    val parent: KoinDeclaration?,
    val annotationTypeAnnotationNames: List<String> = emptyList(),
) {
    val isResolved: Boolean get() = qualifiedName != null

    override fun toString(): String = "@$shortName"
}

/** KSP の `KSValueParameter`。 */
internal class KoinParameter(
    val name: String?,
    val type: KoinType,
    val hasDefault: Boolean,
    val annotations: List<KoinAnnotation>,
)

/**
 * KSP の `KSAnnotated`（クラス・関数・プロパティ）。[isValid] は `validate()`（型の参照がすべて解決できているか）の結果。
 * [symbol] は次のラウンドへ持ち越す（defer）ときの Pointer を作るのに使う。
 */
internal sealed class KoinAnnotated(
    val declaration: KoinDeclaration,
    val annotations: List<KoinAnnotation>,
    val psi: PsiElement,
    val symbol: KaSymbol,
    val isValid: Boolean,
) {
    val packageName: String get() = declaration.packageName
    val simpleName: String get() = declaration.simpleName
    val qualifiedName: String? get() = declaration.qualifiedName
    val parentDeclaration: KoinDeclaration? get() = declaration.parentDeclaration
    val isExpect: Boolean get() = declaration.isExpect
    val isActual: Boolean get() = declaration.isActual
}

/** KSP の `KSClassDeclaration`。 */
internal class KoinClass(
    declaration: KoinDeclaration,
    annotations: List<KoinAnnotation>,
    psi: PsiElement,
    symbol: KaSymbol,
    isValid: Boolean,
    val isObject: Boolean,
    val visibility: Visibility,
    val superTypes: List<KoinType>,
    val primaryConstructorParameters: List<KoinParameter>?,
    private val allFunctionsProvider: () -> List<KoinFunction>,
) : KoinAnnotated(declaration, annotations, psi, symbol, isValid) {
    /** KSP の `getAllFunctions()`（継承した関数を含む）。 */
    fun getAllFunctions(): List<KoinFunction> = allFunctionsProvider()

    override fun toString(): String = declaration.simpleName
}

/** KSP の `KSFunctionDeclaration`（コンストラクタは名前 `<init>`）。 */
internal class KoinFunction(
    declaration: KoinDeclaration,
    annotations: List<KoinAnnotation>,
    psi: PsiElement,
    symbol: KaSymbol,
    isValid: Boolean,
    val returnType: KoinType?,
    val parameters: List<KoinParameter>,
    /** 書いた順の修飾子（KSP の `modifiers`。`suspend`・`override` など）。 */
    val modifiers: List<String>,
    /** 関数の親がクラスのとき（メンバ関数・コンストラクタ）の、そのクラス（KSP の `KSFunctionDeclaration.parent`）。トップレベルなら null。 */
    parentProvider: () -> KoinClass?,
) : KoinAnnotated(declaration, annotations, psi, symbol, isValid) {
    val parent: KoinClass? by lazy(parentProvider)

    override fun toString(): String = declaration.simpleName
}

/** KSP の `KSPropertyDeclaration`。 */
internal class KoinProperty(
    declaration: KoinDeclaration,
    annotations: List<KoinAnnotation>,
    psi: PsiElement,
    symbol: KaSymbol,
    isValid: Boolean,
) : KoinAnnotated(declaration, annotations, psi, symbol, isValid) {
    override fun toString(): String = declaration.simpleName
}

/** `getClassDeclarationByName` などが返す、ライブラリにあるものも含めた宣言（注釈つき）。 */
internal class KoinResolvedDeclaration(
    val declaration: KoinDeclaration,
    val annotations: List<KoinAnnotation>,
) {
    val simpleName: String get() = declaration.simpleName
    val packageName: String get() = declaration.packageName
    val qualifiedName: String? get() = declaration.qualifiedName
    val isExpect: Boolean get() = declaration.isExpect
}
