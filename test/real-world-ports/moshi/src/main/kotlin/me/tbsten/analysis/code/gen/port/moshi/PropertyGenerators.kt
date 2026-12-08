package me.tbsten.analysis.code.gen.port.moshi

import com.intellij.psi.PsiElement
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.KModifier
import me.tbsten.analysis.code.gen.port.moshi.api.DelegateKey
import me.tbsten.analysis.code.gen.port.moshi.api.PropertyGenerator
import me.tbsten.analysis.code.gen.port.moshi.api.TargetProperty
import me.tbsten.analysis.code.gen.port.moshi.api.rawType
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue

// 参考: square/moshi@7f957b18ea123b7bb2ffc9d3c079e680eecf15e1:moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/ksp/MoshiApiUtil.kt
//   （プロパティごとの PropertyGenerator を作る。KSP の Resolver を AA に置き換えて書き直した）

private val TargetProperty.isSettable get() = propertySpec.mutable || parameter != null
private val TargetProperty.isVisible: Boolean
    get() = visibility == KModifier.INTERNAL || visibility == KModifier.PROTECTED || visibility == KModifier.PUBLIC

/** このプロパティの生成器。エラーで使えない、または生成が要らないときは null。 */
internal fun KaSession.generatorOf(
    property: TargetProperty,
    log: Log,
    originalType: PsiElement,
): PropertyGenerator? {
    if (property.jsonIgnore) {
        if (!property.hasDefault) {
            log.error("No default value for transient/ignored property ${property.name}", originalType)
            return null
        }
        return PropertyGenerator(property, DelegateKey(property.type, emptyList()), true)
    }

    if (!property.isVisible) {
        log.error("property ${property.name} is not visible", originalType)
        return null
    }

    if (!property.isSettable) {
        return null // 書き込めないプロパティは無視する
    }

    // パラメータとプロパティの qualifier を合わせる
    val qualifiers = property.parameter?.qualifiers.orEmpty() + property.propertySpec.annotations
    for (jsonQualifier in qualifiers) {
        val qualifierRawType = jsonQualifier.typeName.rawType()
        // Java の注釈も Kotlin の注釈も見られるよう、正規名で探す
        findClassSymbol(qualifierRawType.canonicalName)?.let { annotationElement ->
            annotationElement.annotations[RETENTION_ID].firstOrNull()?.let { retention ->
                val value = retention.arguments.firstOrNull { it.name.asString() == "value" }?.expression
                val entry = (value as? KaAnnotationValue.EnumEntryValue)?.callableId?.callableName?.asString()
                if (entry != null && entry != "RUNTIME") {
                    log.error("JsonQualifier @${qualifierRawType.simpleName} must have RUNTIME retention")
                }
            }
        }
    }

    val jsonQualifierSpecs =
        qualifiers.map {
            it
                .toBuilder()
                .useSiteTarget(AnnotationSpec.UseSiteTarget.FIELD)
                .build()
        }

    return PropertyGenerator(property, DelegateKey(property.type, jsonQualifierSpecs))
}
