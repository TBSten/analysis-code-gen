package me.tbsten.analysis.code.gen.port.moshi

import com.intellij.psi.PsiElement
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.Dependencies
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.types.Variance

// 参考: square/moshi@7f957b18ea123b7bb2ffc9d3c079e680eecf15e1:moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/
//   ksp/{JsonClassSymbolProcessorProvider,TargetTypes}.kt、api/{AdapterGenerator,PropertyGenerator,DelegateKey,TypeRenderer}.kt
//   （どのクラスからどんな JsonAdapter を作るか。KSP の API と KotlinPoet を AA と文字列の組み立てに置き換えて書き直した）

private val JSON_CLASS = ClassId.topLevel(FqName("com.squareup.moshi.JsonClass"))
private val JSON = ClassId.topLevel(FqName("com.squareup.moshi.Json"))
private val JSON_QUALIFIER = ClassId.topLevel(FqName("com.squareup.moshi.JsonQualifier"))

/** Moshi の `Int::class.java` は primitive の int を指す。null を許す型や型引数には boxed の `javaObjectType` を使う。 */
private val PRIMITIVES = setOf("Boolean", "Byte", "Char", "Double", "Float", "Int", "Long", "Short")

/** 範囲外。位置つきで error にして、黙って違うコードを作らない（ADR-079）。 */
private class Unsupported(
    val message: String,
    val element: PsiElement?,
)

/** 型 1 つ。[javaType] は `moshi.adapter(…)` に渡す式、[kotlinType] は `JsonAdapter<…>` に書く型。 */
private class TypeInfo(
    val javaType: String,
    val kotlinType: String,
    /** アダプターの変数名に使う、`ListOfString` のような名前。 */
    val nameHint: String,
    val isPrimitive: Boolean,
    val nullable: Boolean,
)

private class PropertyInfo(
    val name: String,
    val jsonName: String,
    val type: TypeInfo,
    val hasDefault: Boolean,
    val ignored: Boolean,
    val parameterIndex: Int,
)

/** アダプターのフィールド 1 つ。同じ型は 1 つにまとめる（上流の DelegateKey）。 */
private class AdapterField(
    val name: String,
    val type: TypeInfo,
    /** `moshi.adapter(…, "<name>")` に渡す、最初にその型を使ったプロパティの名前。 */
    val firstProperty: String,
)

internal class MoshiNativeProcessor : AnalysisCodegenProcessor {
    override fun process(context: AnalysisCodegenRoundContext) {
        val problems = mutableListOf<Unsupported>()
        if (context.options["moshi.generated"] != null) {
            context.logger.error("Moshi の Native 版はオプション moshi.generated に対応していない（ADR-079）")
            return
        }
        analyze(context.sourceSet.module) {
            for (file in context.newFiles) {
                for (psi in file.collectDescendantsOfType<KtClassOrObject>()) {
                    val symbol = psi.symbol as? KaNamedClassSymbol ?: continue
                    val annotation = symbol.annotations[JSON_CLASS].firstOrNull() ?: continue
                    val generate = generateOf(annotation, psi, problems) ?: continue
                    if (!generate) continue
                    val content = adapterOf(psi, symbol, problems) ?: continue
                    val id = symbol.classId!!
                    val name = id.relativeClassName.asString().replace('.', '_')
                    context.codeGenerator.generateKotlin(
                        id.packageFqName.asString(),
                        "${name}JsonAdapter",
                        Dependencies.isolating(file),
                        content,
                    )
                }
            }
        }
        problems.forEach { context.logger.error(it.message, it.element) }
    }

    /** `@JsonClass(generateAdapter = true)` なら true、false なら対象外、`generator` 付きや引数の書き忘れは範囲外。 */
    private fun generateOf(
        annotation: KaAnnotation,
        psi: PsiElement,
        problems: MutableList<Unsupported>,
    ): Boolean? {
        val args = annotation.arguments.associate { it.name.asString() to it.expression }
        val generator = (args["generator"] as? KaAnnotationValue.ConstantValue)?.value?.value as? String
        if (!generator.isNullOrEmpty()) {
            problems += Unsupported("Moshi の Native 版は @JsonClass(generator = …) に対応していない（ADR-079）", psi)
            return null
        }
        return (args["generateAdapter"] as? KaAnnotationValue.ConstantValue)?.value?.value as? Boolean ?: false
    }

    private fun KaSession.adapterOf(
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        problems: MutableList<Unsupported>,
    ): String? {
        val before = problems.size

        fun fail(message: String): Nothing? {
            problems += Unsupported(message, psi)
            return null
        }
        if (symbol.classKind != KaClassKind.CLASS) return fail("@JsonClass は通常のクラスにだけ付けられる（${symbol.classKind}）")
        if (symbol.modality != KaSymbolModality.FINAL) return fail("@JsonClass のクラスは final にする（abstract・open・sealed は対応外）")
        if (symbol.isInner) return fail("@JsonClass のクラスは inner にできない")
        if (symbol.typeParameters.isNotEmpty()) return fail("Moshi の Native 版は型パラメータを持つクラスに対応していない（ADR-079）")
        if (symbol.visibility == KaSymbolVisibility.PRIVATE || symbol.visibility == KaSymbolVisibility.PROTECTED) {
            return fail("@JsonClass のクラスは public か internal にする")
        }
        if (psi.collectDescendantsOfType<KtProperty> { it.parent?.parent === psi && it.isVar }.isNotEmpty()) {
            return fail("Moshi の Native 版は本体の var プロパティ（コンストラクタ以外から埋めるもの）に対応していない（ADR-079）")
        }
        val constructor = psi.primaryConstructor ?: return fail("@JsonClass のクラスには主コンストラクタが要る")
        val parameters = constructor.valueParameters
        if (parameters.size > 32) return fail("Moshi の Native 版はコンストラクタのパラメータが 32 個を超えるクラスに対応していない（ADR-079）")

        val properties =
            parameters.mapIndexedNotNull { index, parameter ->
                if (!parameter.hasValOrVar()) {
                    problems += Unsupported("コンストラクタのパラメータ ${parameter.name} は val か var のプロパティにする", parameter)
                    return@mapIndexedNotNull null
                }
                val parameterSymbol = parameter.symbol
                var jsonName = parameter.name!!
                var ignored = false
                for (annotation in parameterSymbol.annotations) {
                    when {
                        annotation.classId == JSON -> {
                            val args = annotation.arguments.associate { it.name.asString() to it.expression }
                            (args["name"] as? KaAnnotationValue.ConstantValue)
                                ?.value
                                ?.value
                                ?.let { if (it != "\u0000") jsonName = it as String }
                            ignored = (args["ignore"] as? KaAnnotationValue.ConstantValue)?.value?.value == true
                        }
                        isQualifier(annotation) ->
                            problems +=
                                Unsupported("Moshi の Native 版は @JsonQualifier の注釈に対応していない（ADR-079）", parameter)
                    }
                }
                if (ignored && !parameter.hasDefaultValue()) {
                    problems += Unsupported("@Json(ignore = true) のパラメータ ${parameter.name} には既定値が要る", parameter)
                    return@mapIndexedNotNull null
                }
                val type = typeOf(parameterSymbol.returnType, parameter, problems) ?: return@mapIndexedNotNull null
                PropertyInfo(parameter.name!!, jsonName, type, parameter.hasDefaultValue(), ignored, index)
            }
        if (problems.size != before) return null
        return render(symbol, properties)
    }

    private fun KaSession.isQualifier(annotation: KaAnnotation): Boolean {
        val id = annotation.classId ?: return false
        val annotationClass = findClass(id) ?: return false
        return annotationClass.annotations.any { it.classId == JSON_QUALIFIER }
    }

    private fun KaSession.typeOf(
        rawType: KaType,
        element: PsiElement,
        problems: MutableList<Unsupported>,
    ): TypeInfo? {
        val type = rawType.fullyExpandedType
        val classType = type as? KaClassType
        if (classType == null || type is KaFunctionType) {
            problems += Unsupported("Moshi の Native 版は型 ${renderType(type)} に対応していない（ADR-079）", element)
            return null
        }
        val id = classType.classId
        if (id.asFqNameString() == "kotlin.Array") {
            problems += Unsupported("Moshi の Native 版は配列型に対応していない（ADR-079）", element)
            return null
        }
        val nullable = type.isMarkedNullable
        val symbol = classType.symbol as? KaNamedClassSymbol
        val raw = id.asFqNameString().escapedFqName()
        val simple = id.shortClassName.asString()
        val isPrimitive = id.packageFqName.asString() == "kotlin" && simple in PRIMITIVES
        val rawLiteral =
            when {
                isPrimitive && nullable -> "$raw::class.javaObjectType"
                else -> "$raw::class.java"
            }
        val question = if (nullable) "?" else ""
        if (classType.typeArguments.isEmpty()) {
            return TypeInfo(rawLiteral, "${renderedClass(id)}$question", simple, isPrimitive, nullable)
        }
        val arguments =
            classType.typeArguments.mapIndexed { i, argument ->
                if (argument is KaStarTypeProjection) {
                    problems += Unsupported("Moshi の Native 版は星型の型引数（*）に対応していない（ADR-079）", element)
                    return null
                }
                val projection = argument as KaTypeArgumentWithVariance
                val inner = typeOf(projection.type, element, problems) ?: return null
                val declared = symbol?.typeParameters?.getOrNull(i)?.variance ?: Variance.INVARIANT
                val innerSymbol = (projection.type.fullyExpandedType as? KaClassType)?.symbol as? KaNamedClassSymbol
                val argumentLiteral =
                    inner.javaType.let {
                        if (inner.isPrimitive) {
                            it.replace(
                                "::class.java",
                                "::class.javaObjectType",
                            )
                        } else {
                            it
                        }
                    }
                // Java では `List<? extends String>`。型引数が final なら wildcard 無しで同じ型を指す（上流の TypeRenderer と同じ）
                val needsWildcard = innerSymbol?.modality != KaSymbolModality.FINAL
                val expression =
                    when {
                        projection.variance == Variance.OUT_VARIANCE || (declared == Variance.OUT_VARIANCE && needsWildcard) ->
                            "Types.subtypeOf($argumentLiteral)"
                        projection.variance == Variance.IN_VARIANCE || (declared == Variance.IN_VARIANCE && needsWildcard) ->
                            "Types.supertypeOf($argumentLiteral)"
                        else -> argumentLiteral
                    }
                Triple(expression, inner, projection.variance)
            }
        val javaType = "Types.newParameterizedType($raw::class.java, ${arguments.joinToString(", ") { it.first }})"
        val kotlinArgs =
            arguments.joinToString(", ") { (_, inner, variance) ->
                val prefix = if (variance == Variance.INVARIANT) "" else "${variance.label} "
                "$prefix${inner.kotlinType}"
            }
        val hint = simple + "Of" + arguments.joinToString("And") { it.second.nameHint }
        return TypeInfo(javaType, "${renderedClass(id)}<$kotlinArgs>$question", hint, false, nullable)
    }

    @OptIn(KaExperimentalApi::class)
    private fun KaSession.renderType(type: KaType): String = type.render(KaTypeRendererForSource.WITH_QUALIFIED_NAMES, Variance.INVARIANT)

    private fun renderedClass(id: ClassId): String = id.asFqNameString().escapedFqName()

    private fun render(
        symbol: KaNamedClassSymbol,
        properties: List<PropertyInfo>,
    ): String {
        val id = symbol.classId!!
        val className = id.relativeClassName.asString().escapedFqName()
        val adapterName = id.relativeClassName.asString().replace('.', '_') + "JsonAdapter"
        val visibility = if (symbol.visibility == KaSymbolVisibility.INTERNAL) "internal" else "public"
        val serialized = properties.filter { !it.ignored }
        val hasDefaults = properties.any { it.hasDefault }

        // アダプターのフィールド（同じ型は 1 つ）
        val fields = mutableListOf<AdapterField>()
        val fieldOf = mutableMapOf<String, AdapterField>()
        val usedNames = mutableSetOf("options", "constructorRef", "moshi")
        for (property in serialized) {
            val key = property.type.kotlinType + "|" + property.type.javaType
            fieldOf.getOrPut(key) {
                val base = (if (property.type.nullable) "nullable" else "") + property.type.nameHint
                var name = base.replaceFirstChar { it.lowercase() } + "Adapter"
                var n = 2
                while (!usedNames.add(name)) name = base.replaceFirstChar { it.lowercase() } + "Adapter${n++}"
                AdapterField(name, property.type, property.name).also(fields::add)
            }
        }

        fun adapter(property: PropertyInfo) = fieldOf.getValue(property.type.kotlinType + "|" + property.type.javaType).name

        return buildString {
            appendLine("// Code generated by moshi-kotlin-codegen. Do not edit.")
            appendLine("@file:Suppress(\"DEPRECATION\", \"unused\", \"UNUSED_PARAMETER\", \"ClassName\", \"REDUNDANT_PROJECTION\",")
            appendLine("    \"RedundantExplicitType\", \"LocalVariableName\", \"RedundantVisibilityModifier\",")
            appendLine("    \"PLATFORM_CLASS_MAPPED_TO_KOTLIN\", \"IMPLICIT_NOTHING_TYPE_ARGUMENT_IN_RETURN_POSITION\")")
            appendLine()
            appendLine("package ${id.packageFqName.asString()}")
            appendLine()
            appendLine("import com.squareup.moshi.JsonAdapter")
            appendLine("import com.squareup.moshi.JsonReader")
            appendLine("import com.squareup.moshi.JsonWriter")
            appendLine("import com.squareup.moshi.Moshi")
            appendLine("import com.squareup.moshi.Types")
            appendLine("import com.squareup.moshi.`internal`.Util")
            appendLine("import java.lang.reflect.Constructor")
            appendLine()
            appendLine("$visibility class $adapterName(")
            appendLine("  moshi: Moshi,")
            appendLine(") : JsonAdapter<$className>() {")
            val names = serialized.joinToString(", ") { "\"${it.jsonName.escapedString()}\"" }
            appendLine("  private val options: JsonReader.Options = JsonReader.Options.of($names)")
            appendLine()
            for (field in fields) {
                appendLine("  private val ${field.name}: JsonAdapter<${field.type.kotlinType}> =")
                appendLine(
                    "      moshi.adapter(${field.type.javaType}, kotlin.collections.emptySet(), \"${field.firstProperty.escapedString()}\")",
                )
                appendLine()
            }
            if (hasDefaults) {
                appendLine("  @kotlin.jvm.Volatile")
                appendLine("  private var constructorRef: Constructor<$className>? = null")
                appendLine()
            }
            appendLine("  public override fun toString(): String = \"GeneratedJsonAdapter(${id.relativeClassName.asString()})\"")
            appendLine()
            appendLine("  public override fun fromJson(reader: JsonReader): $className {")
            for (property in properties) {
                val initial =
                    if (property.hasDefault &&
                        property.type.isPrimitive &&
                        !property.type.nullable
                    ) {
                        primitiveZero(property.type)
                    } else {
                        "null"
                    }
                val type = if (property.type.nullable) property.type.kotlinType else "${property.type.kotlinType}?"
                appendLine("    var ${property.name.escapedIdentifier()}: $type = $initial")
            }
            if (hasDefaults) appendLine("    var mask0 = -1")
            appendLine("    reader.beginObject()")
            appendLine("    while (reader.hasNext()) {")
            appendLine("      when (reader.selectName(options)) {")
            serialized.forEachIndexed { index, property ->
                val variable = property.name.escapedIdentifier()
                val read =
                    if (property.type.nullable) {
                        "${adapter(property)}.fromJson(reader)"
                    } else {
                        "${adapter(property)}.fromJson(reader) ?: throw Util.unexpectedNull(\"${property.name.escapedString()}\", " +
                            "\"${property.jsonName.escapedString()}\", reader)"
                    }
                if (property.hasDefault) {
                    appendLine("        $index -> {")
                    appendLine("          $variable = $read")
                    appendLine("          mask0 = mask0 and (1 shl ${property.parameterIndex}).inv()")
                    appendLine("        }")
                } else {
                    appendLine("        $index -> $variable = $read")
                }
            }
            appendLine("        -1 -> {")
            appendLine("          // Unknown name, skip it.")
            appendLine("          reader.skipName()")
            appendLine("          reader.skipValue()")
            appendLine("        }")
            appendLine("      }")
            appendLine("    }")
            appendLine("    reader.endObject()")

            fun required(property: PropertyInfo): String {
                val variable = property.name.escapedIdentifier()
                return if (property.type.nullable || property.hasDefault) {
                    variable
                } else {
                    "$variable ?: throw Util.missingProperty(\"${property.name.escapedString()}\", \"${property.jsonName.escapedString()}\", reader)"
                }
            }
            if (!hasDefaults) {
                appendLine("    return $className(")
                appendLine(properties.joinToString(",\n") { "        ${it.name.escapedIdentifier()} = ${required(it)}" })
                appendLine("    )")
            } else {
                // 既定値のあるパラメータがすべて読めたら直接呼び、足りなければ synthetic の既定値つきコンストラクタを reflection で呼ぶ（上流と同じ）
                val defaultBits = properties.filter { it.hasDefault }.fold(0) { acc, p -> acc or (1 shl p.parameterIndex) }
                val allSet = (-1) and defaultBits.inv()
                appendLine("    if (mask0 == ${hex(allSet)}) {")
                appendLine("      // All parameters with defaults are set, invoke the constructor directly")
                appendLine("      return $className(")
                appendLine(
                    properties.joinToString(",\n") {
                        val variable = it.name.escapedIdentifier()
                        val value = if (it.hasDefault && !it.type.nullable) "$variable as ${it.type.kotlinType}" else required(it)
                        "          $variable = $value"
                    },
                )
                appendLine("      )")
                appendLine("    } else {")
                appendLine("      // Reflectively invoke the synthetic defaults constructor")
                appendLine("      @Suppress(\"UNCHECKED_CAST\")")
                appendLine("      val localConstructor: Constructor<$className> = this.constructorRef ?:")
                val classes =
                    properties.joinToString(", ") {
                        val raw = it.type.javaType.let { literal -> if (literal.startsWith("Types.")) rawClassOf(it) else literal }
                        if (it.type.isPrimitive && !it.type.nullable) raw.replace("::class.java", "::class.javaPrimitiveType") else raw
                    }
                appendLine(
                    "          $className::class.java.getDeclaredConstructor($classes, Int::class.javaPrimitiveType, Util.DEFAULT_CONSTRUCTOR_MARKER).also {",
                )
                appendLine("          this.constructorRef = it }")
                appendLine("      return localConstructor.newInstance(")
                appendLine(
                    properties.joinToString(",\n") {
                        "          ${if (it.hasDefault) it.name.escapedIdentifier() else required(it)}"
                    } + ",",
                )
                appendLine("          mask0,")
                appendLine("          /* DefaultConstructorMarker */ null")
                appendLine("      )")
                appendLine("    }")
            }
            appendLine("  }")
            appendLine()
            appendLine("  public override fun toJson(writer: JsonWriter, value_: $className?) {")
            appendLine("    if (value_ == null) {")
            appendLine("      throw java.lang.NullPointerException(\"value_ was null! Wrap in .nullSafe() to write nullable values.\")")
            appendLine("    }")
            appendLine("    writer.beginObject()")
            for (property in serialized) {
                appendLine("    writer.name(\"${property.jsonName.escapedString()}\")")
                appendLine("    ${adapter(property)}.toJson(writer, value_.${property.name.escapedIdentifier()})")
            }
            appendLine("    writer.endObject()")
            appendLine("  }")
            appendLine("}")
        }
    }

    /** `Types.newParameterizedType(List::class.java, …)` の先頭の `List::class.java` を取り出す（コンストラクタを探すときの消去された型）。 */
    private fun rawClassOf(property: PropertyInfo): String =
        property.type.javaType
            .removePrefix("Types.newParameterizedType(")
            .substringBefore(", ")

    private fun primitiveZero(type: TypeInfo): String =
        when (type.kotlinType) {
            "kotlin.Boolean" -> "false"
            "kotlin.Long" -> "0L"
            "kotlin.Float" -> "0f"
            "kotlin.Double" -> "0.0"
            "kotlin.Char" -> "'\\u0000'"
            "kotlin.Byte" -> "0.toByte()"
            "kotlin.Short" -> "0.toShort()"
            else -> "0"
        }

    private fun hex(value: Int): String = "0x${Integer.toHexString(value)}.toInt()"
}

private val KEYWORDS =
    setOf(
        "as",
        "break",
        "class",
        "continue",
        "do",
        "else",
        "false",
        "for",
        "fun",
        "if",
        "in",
        "interface",
        "is",
        "null",
        "object",
        "package",
        "return",
        "super",
        "this",
        "throw",
        "true",
        "try",
        "typealias",
        "typeof",
        "val",
        "var",
        "when",
        "while",
    )

private fun String.escapedIdentifier(): String = if (this in KEYWORDS || !Regex("[A-Za-z_][A-Za-z0-9_]*").matches(this)) "`$this`" else this

private fun String.escapedFqName(): String = split('.').joinToString(".") { it.escapedIdentifier() }

private fun String.escapedString(): String = replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
