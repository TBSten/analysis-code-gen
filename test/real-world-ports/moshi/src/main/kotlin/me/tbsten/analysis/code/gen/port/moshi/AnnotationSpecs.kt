package me.tbsten.analysis.code.gen.port.moshi

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtParameter

// 参考: square/moshi@7f957b18ea123b7bb2ffc9d3c079e680eecf15e1:moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/ksp/KspUtil.kt
//   （注釈 → AnnotationSpec。KSP の KSAnnotation の代わりに AA の KaAnnotation から作る）

internal val JSON_CLASS_ID = ClassId.topLevel(FqName("com.squareup.moshi.JsonClass"))
internal val JSON_ID = ClassId.topLevel(FqName("com.squareup.moshi.Json"))
internal val JSON_QUALIFIER_ID = ClassId.topLevel(FqName("com.squareup.moshi.JsonQualifier"))
internal val TRANSIENT_ID = ClassId.topLevel(FqName("kotlin.jvm.Transient"))
internal val RETENTION_ID = ClassId.topLevel(FqName("kotlin.annotation.Retention"))

internal fun KaSession.isJsonQualifier(annotation: KaAnnotation): Boolean {
    val id = annotation.classId ?: return false
    val symbol = findClass(id) ?: return false
    return symbol.annotations.any { it.classId == JSON_QUALIFIER_ID }
}

internal fun KaSession.toAnnotationSpec(annotation: KaAnnotation): AnnotationSpec {
    val builder = AnnotationSpec.builder(annotation.classId!!.toClassName())
    val explicit = annotation.arguments.associateBy { it.name.asString() }
    // KSP の KSAnnotation.arguments は、書かなかった引数も既定値で含み、注釈クラスのコンストラクタの並びになる
    val parameters =
        findClass(annotation.classId!!)
            ?.declaredMemberScope
            ?.constructors
            ?.firstOrNull { it.isPrimary }
            ?.valueParameters
    val names = parameters?.map { it.name.asString() } ?: annotation.arguments.map { it.name.asString() }
    for (name in names) {
        val member = CodeBlock.builder()
        member.add("%L = ", name)
        val argument = explicit[name]
        if (argument != null) {
            addValueToBlock(argument.expression, member)
        } else {
            val default = (parameters?.first { it.name.asString() == name }?.psi as? KtParameter)?.defaultValue?.evaluate() ?: continue
            member.add(memberForValue(default.value ?: continue))
        }
        builder.addMember(member.build())
    }
    return builder.build()
}

private fun KaSession.addValueToBlock(
    value: KaAnnotationValue,
    member: CodeBlock.Builder,
) {
    when (value) {
        is KaAnnotationValue.ArrayValue -> {
            member.add("arrayOf(⇥⇥")
            value.values.forEachIndexed { index, inner ->
                if (index > 0) member.add(", ")
                addValueToBlock(inner, member)
            }
            member.add("⇤⇤)")
        }
        is KaAnnotationValue.ClassLiteralValue -> member.add("%T::class", ((value.type as KaClassType).classId).toClassName())
        is KaAnnotationValue.EnumEntryValue -> {
            val callable = value.callableId!!
            member.add("%T.%L", callable.classId!!.toClassName(), callable.callableName.asString())
        }
        is KaAnnotationValue.NestedAnnotationValue -> member.add("%L", toAnnotationSpec(value.annotation))
        is KaAnnotationValue.ConstantValue -> member.add(memberForValue(value.value.value ?: "null"))
        else -> error("Unsupported annotation value: $value")
    }
}

/** 上流の `memberForValue`。`Float` に `f` を付けるなど。 */
private fun memberForValue(value: Any): CodeBlock =
    when (value) {
        is String -> CodeBlock.of("%S", value)
        is Float -> CodeBlock.of("%Lf", value)
        is Double -> CodeBlock.of("%L", value)
        is Char -> CodeBlock.of("$value.toChar()")
        is Byte -> CodeBlock.of("$value.toByte()")
        is Short -> CodeBlock.of("$value.toShort()")
        else -> CodeBlock.of("%L", value)
    }

internal fun ClassName.canonicalClassId(): ClassId = ClassId(FqName(packageName), FqName(simpleNames.joinToString(".")), false)

internal fun KaSession.findClassSymbol(canonicalName: String): KaClassSymbol? {
    // `a.b.C.D` のような入れ子は、パッケージ部分を後ろから縮めて探す
    val parts = canonicalName.split('.')
    for (split in parts.size - 1 downTo 0) {
        val id = ClassId(FqName(parts.take(split).joinToString(".")), FqName(parts.drop(split).joinToString(".")), false)
        findClass(id)?.let { return it }
    }
    return null
}
