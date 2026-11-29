package me.tbsten.analysis.code.gen.port.cream.ks

import me.tbsten.analysis.code.gen.port.cream.runtime.CREAM_PACKAGE
import me.tbsten.analysis.code.gen.port.cream.runtime.DefaultAccessorPropertyName
import me.tbsten.analysis.code.gen.port.cream.runtime.DefaultCopyFunctionName

/**
 * cream-runtime の注釈の、省略された引数の既定値（KSP2 は省略された引数の既定値も `arguments` に入れて返すので同じにする）。
 * 値は cream-runtime の宣言（`val kdoc: KDoc = KDoc()` など）から写した。
 */
internal object CreamAnnotationDefaults {
    private const val KDOC = "$CREAM_PACKAGE.KDoc"
    private const val VISIBILITY = "$CREAM_PACKAGE.CopyVisibility"

    private fun kdoc(
        env: KsEnv,
        parent: KSNode,
    ): Any? = KsAnnotation(env, null, KDOC, null, parent)

    private val visibility: (KsEnv, KSNode) -> Any? = { _, _ -> KSEnumEntryValue("INHERIT", VISIBILITY) }
    private val kdocDefault: (KsEnv, KSNode) -> Any? = { env, parent -> kdoc(env, parent) }
    private val funName: (KsEnv, KSNode) -> Any? = { _, _ -> DefaultCopyFunctionName }
    private val emptyList: (KsEnv, KSNode) -> Any? = { _, _ -> emptyList<Any?>() }
    private val no: (KsEnv, KSNode) -> Any? = { _, _ -> false }

    private val table: Map<String, Map<String, (KsEnv, KSNode) -> Any?>> =
        mapOf(
            "$CREAM_PACKAGE.CopyTo" to mapOf("kdoc" to kdocDefault, "visibility" to visibility, "funName" to funName),
            "$CREAM_PACKAGE.CopyFrom" to mapOf("kdoc" to kdocDefault, "visibility" to visibility, "funName" to funName),
            "$CREAM_PACKAGE.CombineTo" to mapOf("kdoc" to kdocDefault, "visibility" to visibility, "funName" to funName),
            "$CREAM_PACKAGE.CombineFrom" to mapOf("kdoc" to kdocDefault, "visibility" to visibility, "funName" to funName),
            "$CREAM_PACKAGE.CopyToChildren" to
                mapOf("notCopyToObject" to no, "kdoc" to kdocDefault, "visibility" to visibility, "funName" to funName),
            "$CREAM_PACKAGE.CopyMapping" to
                mapOf(
                    "canReverse" to no,
                    "properties" to emptyList,
                    "excludes" to emptyList,
                    "kdoc" to kdocDefault,
                    "funName" to funName,
                    "visibility" to visibility,
                ),
            "$CREAM_PACKAGE.CombineMapping" to
                mapOf(
                    "properties" to emptyList,
                    "excludes" to emptyList,
                    "kdoc" to kdocDefault,
                    "visibility" to visibility,
                    "funName" to funName,
                ),
            "$CREAM_PACKAGE.SealedCopy" to
                mapOf(
                    "funName" to funName,
                    "nonCopyableStrategy" to { _, _ -> KSEnumEntryValue("ERROR", "$CREAM_PACKAGE.NonCopyableStrategy") },
                    "kdoc" to kdocDefault,
                    "visibility" to visibility,
                ),
            "$CREAM_PACKAGE.ChildOptionals" to
                mapOf(
                    "propertyName" to { _, _ -> DefaultAccessorPropertyName },
                    "kdoc" to kdocDefault,
                    "visibility" to visibility,
                ),
            "$CREAM_PACKAGE.ParentOptional" to
                mapOf(
                    "propertyName" to { _, _ -> DefaultAccessorPropertyName },
                    "kdoc" to kdocDefault,
                    "visibility" to visibility,
                ),
            KDOC to mapOf("description" to { _, _ -> "" }, "examples" to emptyList),
        )

    fun of(annotationFqName: String): Map<String, (KsEnv, KSNode) -> Any?> = table[annotationFqName].orEmpty()
}
