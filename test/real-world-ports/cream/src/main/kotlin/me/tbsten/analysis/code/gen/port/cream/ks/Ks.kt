package me.tbsten.analysis.code.gen.port.cream.ks

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile

// KSP のシンボルと同じ形の、読み取り専用のシンボルモデル（ADR-105）。
// 上流 cream の生成層（core / feature）は KSP の型（KSClassDeclaration など）で書かれているので、
// その生成層をほぼそのまま使えるよう、名前と形を KSP に合わせている。実体は AA（KsAa*.kt）で、KSP の API は一切使わない。
// 参考: google/ksp の api/src/main/kotlin/com/google/devtools/ksp/symbol/（名前と形だけを参考にし、コードは写していない）

internal interface KSNode {
    val parent: KSNode?

    /** 診断の位置に使う PSI。ライブラリのシンボルは null。 */
    val psi: PsiElement?

    val containingFile: KSFile?
}

internal interface KSName {
    fun asString(): String

    fun getShortName(): String

    fun getQualifier(): String
}

internal interface KSFile : KSNode {
    val fileName: String
    val packageName: KSName
    val psiFile: PsiFile
}

internal interface KSAnnotated : KSNode {
    val annotations: Sequence<KSAnnotation>
}

internal interface KSAnnotation : KSNode {
    val annotationType: KSTypeReference
    val arguments: List<KSValueArgument>
    val shortName: KSName
}

internal interface KSValueArgument : KSNode {
    val name: KSName?
    val value: Any?
}

/** アノテーション引数の enum の値。KSP では KSClassDeclaration（enum entry）で返るが、cream は名前しか読まない。 */
internal class KSEnumEntryValue(
    val simpleName: String,
    val enumFqName: String,
)

internal enum class Modifier {
    PUBLIC,
    PRIVATE,
    INTERNAL,
    PROTECTED,
    ABSTRACT,
    OPEN,
    FINAL,
    SEALED,
    INNER,
    DATA,
    ENUM,
    ANNOTATION,
    VALUE,
    INLINE,
    FUN,
    OVERRIDE,
    LATEINIT,
    VARARG,
    COMPANION,
    EXPECT,
    ACTUAL,
}

internal enum class Visibility { PUBLIC, PRIVATE, PROTECTED, INTERNAL, LOCAL, JAVA_PACKAGE }

internal enum class ClassKind { INTERFACE, CLASS, ENUM_CLASS, ENUM_ENTRY, OBJECT, ANNOTATION_CLASS }

internal enum class Variance(
    val label: String,
) {
    STAR("*"),
    INVARIANT(""),
    COVARIANT("out"),
    CONTRAVARIANT("in"),
}

internal enum class Nullability { NULLABLE, NOT_NULL, PLATFORM }

internal interface KSDeclaration : KSAnnotated {
    val simpleName: KSName
    val qualifiedName: KSName?
    val packageName: KSName
    val modifiers: Set<Modifier>
    val parentDeclaration: KSDeclaration?
    val typeParameters: List<KSTypeParameter>
    val docString: String?
}

internal interface KSClassDeclaration : KSDeclaration {
    val classKind: ClassKind
    val primaryConstructor: KSFunctionDeclaration?
    val superTypes: Sequence<KSTypeReference>
    val declarations: Sequence<KSDeclaration>
    val isCompanionObject: Boolean

    fun getSealedSubclasses(): Sequence<KSClassDeclaration>

    fun getAllProperties(): Sequence<KSPropertyDeclaration>

    fun getAllFunctions(): Sequence<KSFunctionDeclaration>

    fun asStarProjectedType(): KSType

    fun asType(typeArguments: List<KSTypeArgument>): KSType
}

internal interface KSFunctionDeclaration : KSDeclaration {
    val parameters: List<KSValueParameter>
    val returnType: KSTypeReference?
    val isConstructor: Boolean
}

internal interface KSPropertyDeclaration : KSDeclaration {
    val type: KSTypeReference
    val isMutable: Boolean
    val extensionReceiver: KSTypeReference?
}

internal interface KSValueParameter : KSAnnotated {
    val name: KSName?
    val type: KSTypeReference
    val isVararg: Boolean
    val hasDefault: Boolean
}

internal interface KSTypeAlias : KSDeclaration {
    val name: KSName
    val type: KSTypeReference
}

internal interface KSTypeParameter : KSDeclaration {
    val name: KSName
    val bounds: Sequence<KSTypeReference>
    val variance: Variance
    val isReified: Boolean
}

internal interface KSTypeReference : KSAnnotated {
    fun resolve(): KSType
}

internal interface KSTypeArgument : KSAnnotated {
    val variance: Variance
    val type: KSTypeReference?
}

internal interface KSType {
    val declaration: KSDeclaration
    val arguments: List<KSTypeArgument>
    val nullability: Nullability
    val isMarkedNullable: Boolean
    val isError: Boolean

    fun isAssignableFrom(that: KSType): Boolean

    fun makeNullable(): KSType

    fun makeNotNullable(): KSType

    fun starProjection(): KSType
}

/** KSP の `KSPLogger`。`node` の PSI を位置に使う。 */
internal interface KSPLogger {
    fun logging(
        message: String,
        symbol: KSNode? = null,
    )

    fun info(
        message: String,
        symbol: KSNode? = null,
    )

    fun warn(
        message: String,
        symbol: KSNode? = null,
    )

    fun error(
        message: String,
        symbol: KSNode? = null,
    )

    fun exception(e: Throwable)
}
