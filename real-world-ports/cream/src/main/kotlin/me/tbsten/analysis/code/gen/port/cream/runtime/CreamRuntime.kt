@file:Suppress("ktlint:standard:property-naming")

package me.tbsten.analysis.code.gen.port.cream.runtime

// cream-runtime（me.tbsten.cream）の名前と定数。Native 版は cream-runtime に依存せず、注釈を名前で見つける（上流は KClass で見つける）。
// 参考: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-runtime/src/commonMain/kotlin/me/tbsten/cream/

/** cream-runtime の注釈 1 つ。上流の `CopyTo::class` に当たる。 */
internal open class CreamAnnotation(
    val qualifiedName: String,
) {
    val simpleName: String get() = qualifiedName.substringAfterLast('.')

    override fun toString(): String = qualifiedName
}

private const val CREAM = "me.tbsten.cream"

internal object CopyTo : CreamAnnotation("$CREAM.CopyTo") {
    object Map : CreamAnnotation("$CREAM.CopyTo.Map")

    object Exclude : CreamAnnotation("$CREAM.CopyTo.Exclude")
}

internal object CopyFrom : CreamAnnotation("$CREAM.CopyFrom") {
    object Map : CreamAnnotation("$CREAM.CopyFrom.Map")

    object Exclude : CreamAnnotation("$CREAM.CopyFrom.Exclude")
}

internal object CopyToChildren : CreamAnnotation("$CREAM.CopyToChildren") {
    object Map : CreamAnnotation("$CREAM.CopyToChildren.Map")

    object Exclude : CreamAnnotation("$CREAM.CopyToChildren.Exclude")
}

internal object CombineTo : CreamAnnotation("$CREAM.CombineTo") {
    object Map : CreamAnnotation("$CREAM.CombineTo.Map")

    object Exclude : CreamAnnotation("$CREAM.CombineTo.Exclude")
}

internal object CombineFrom : CreamAnnotation("$CREAM.CombineFrom") {
    object Map : CreamAnnotation("$CREAM.CombineFrom.Map")

    object Exclude : CreamAnnotation("$CREAM.CombineFrom.Exclude")
}

internal object CopyMapping : CreamAnnotation("$CREAM.CopyMapping") {
    object Map : CreamAnnotation("$CREAM.CopyMapping.Map")
}

internal object CombineMapping : CreamAnnotation("$CREAM.CombineMapping") {
    object Map : CreamAnnotation("$CREAM.CombineMapping.Map")
}

internal object SealedCopy : CreamAnnotation("$CREAM.SealedCopy") {
    object Via : CreamAnnotation("$CREAM.SealedCopy.Via")

    object Map : CreamAnnotation("$CREAM.SealedCopy.Map")

    object Exclude : CreamAnnotation("$CREAM.SealedCopy.Exclude")
}

internal object ChildOptionals : CreamAnnotation("$CREAM.ChildOptionals") {
    object Exclude : CreamAnnotation("$CREAM.ChildOptionals.Exclude")
}

internal object ParentOptional : CreamAnnotation("$CREAM.ParentOptional")

internal object KDoc : CreamAnnotation("$CREAM.KDoc")

/** cream-runtime の注釈（入れ子を含む）すべて。範囲外を黙って無視しないための一覧ではなく、`@Deprecated` など外の注釈と区別するために使う。 */
internal const val CREAM_PACKAGE = CREAM

internal enum class CopyVisibility {
    INHERIT,
    PUBLIC,
    INTERNAL,
}

internal enum class NonCopyableStrategy {
    ERROR,
    RETURN_AS_IS,
    RETURN_NULL,
}

// CopyFunctionNameToken.kt・AccessorPropertyNameToken.kt
internal const val DefaultCopyFunctionName: String = "{{cream:DefaultCopyFunctionName}}"
internal const val CopyTargetSimpleName: String = "{{cream:CopyTargetSimpleName}}"
internal const val copy_target_simple_name: String = "{{cream:copy_target_simple_name}}"
internal const val CopyTargetUnderPackage: String = "{{cream:CopyTargetUnderPackage}}"
internal const val copy_target_under_package: String = "{{cream:copy_target_under_package}}"
internal const val CopyTargetInnerName: String = "{{cream:CopyTargetInnerName}}"
internal const val copy_target_inner_name: String = "{{cream:copy_target_inner_name}}"
internal const val CopyTargetFullName: String = "{{cream:CopyTargetFullName}}"
internal const val copy_target_full_name: String = "{{cream:copy_target_full_name}}"
internal const val DefaultAccessorPropertyName: String = "{{cream:DefaultAccessorPropertyName}}"
