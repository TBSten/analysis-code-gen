package me.tbsten.analysis.code.gen.port.koin

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.Dependencies
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

// 参考: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/
//   BuilderProcessor.kt・scanner/{KoinMetaDataScanner,ModuleScanner,ClassComponentScanner}.kt・metadata/{KoinMetaData,AnnotationMetadata}.kt・
//   generator/{KoinCodeGenerator,ModuleWriter,ClassModuleWriter,DefinitionWriter,AbstractFileWriter,Templates}.kt
//   （どのクラスをどのモジュールに入れ、どんな module { } を書くか。KSP の API を AA に置き換えて書き直した）

private const val KOIN_ANNOTATION_PACKAGE = "org.koin.core.annotation"
private val MODULE = annotation("Module")
private val COMPONENT_SCAN = annotation("ComponentScan")
private val SINGLE = annotation("Single")
private val FACTORY = annotation("Factory")
private val SUPPORTED = setOf(MODULE, COMPONENT_SCAN, SINGLE, FACTORY)

/** `binds` に入れても意味が無いので束縛しない型（上流の BLOCKED_TYPES と同じ）。 */
private val BLOCKED_BINDINGS = setOf("Any", "ViewModel", "CoroutineWorker", "ListenableWorker")

private fun annotation(name: String) = ClassId.topLevel(FqName("$KOIN_ANNOTATION_PACKAGE.$name"))

/** Koin の `Module` の入れ子や `Single` の入れ子など、範囲外。位置つきの error にする（ADR-079）。 */
private class Unsupported(
    val message: String,
    val element: PsiElement?,
)

/** @Module のクラス 1 つ。 */
private class ModuleInfo(
    val packageName: String,
    val name: String,
    val isObject: Boolean,
    val isInternal: Boolean,
    val createdAtStart: Boolean,
    val scans: List<String>,
    val includes: List<Include>,
    val file: KtFile,
) {
    val definitions = mutableListOf<DefinitionInfo>()

    fun accepts(definitionPackage: String): Boolean =
        scans.any { scan ->
            if (scan.isEmpty()) {
                definitionPackage.contains(packageName, ignoreCase = true)
            } else {
                scan.toGlob().matches(definitionPackage)
            }
        }
}

private class Include(
    val packageName: String,
    val name: String,
    val isObject: Boolean,
)

/** @Single / @Factory のクラス 1 つ。 */
private class DefinitionInfo(
    val keyword: String,
    val packageName: String,
    val className: String,
    val createdAtStart: Boolean,
    val parameters: List<String>,
    val bindings: List<String>,
    val file: KtFile,
) {
    val qualifiedName: String get() = if (packageName.isEmpty()) className else "$packageName.$className"
}

/** 上流の GlobToRegex と同じ: `*` は 1 階層・`**` は何階層でも。`*` を含まなければ前方一致（サブパッケージも含む）。 */
private fun String.toGlob(): Regex {
    val body =
        replace(".", "\\.")
            .replace("**", "\u0000")
            .replace("*", "[^.]*")
            .replace("\u0000", ".*")
    return Regex("^${if ('*' in this) body else "$body.*"}$", RegexOption.IGNORE_CASE)
}

internal class KoinNativeProcessor(
    rawOptions: Map<String, String>,
) : AnalysisCodegenProcessor {
    private val generationPackage = rawOptions["KOIN_GENERATION_PACKAGE"]?.takeIf { it.isNotBlank() } ?: "org.koin.ksp.generated"
    private val unsupportedOptions =
        listOf("KOIN_CONFIG_CHECK", "KOIN_DEFAULT_MODULE", "KOIN_EXPORT_DEFINITIONS")
            .filter { rawOptions[it]?.toBooleanStrictOrNull() == true }

    override fun process(context: AnalysisCodegenRoundContext) {
        // モジュールの中身はスキャン範囲の全ファイルで決まる。生成物は注釈を持たないので、最初のラウンドだけ見ればよい
        if (context.round != 1) return
        unsupportedOptions.forEach { context.logger.error("Koin の Native 版はオプション $it=true に対応していない（ADR-079）") }
        if (unsupportedOptions.isNotEmpty()) return

        val problems = mutableListOf<Unsupported>()
        val modules = analyze(context.sourceSet.module) { collect(context.allFiles, problems) }
        problems.forEach { context.logger.error(it.message, it.element) }
        if (problems.isNotEmpty()) return
        modules.forEach { module ->
            val inputs: List<PsiFile> = (listOf(module.file) + module.definitions.map { it.file }).distinct()
            // 定義の増減でモジュールの中身が変わる（スキャン範囲）ので、集約として依存を宣言する
            context.codeGenerator.generateKotlin(
                generationPackage,
                "${module.name}Gen${module.packageName.replace('.', '$')}",
                Dependencies.aggregating(inputs),
                render(module),
            )
        }
    }

    private fun KaSession.collect(
        files: List<KtFile>,
        problems: MutableList<Unsupported>,
    ): List<ModuleInfo> {
        val modules = mutableListOf<ModuleInfo>()
        val definitions = mutableListOf<DefinitionInfo>()
        for (file in files) {
            for (psi in file.collectDescendantsOfType<KtClassOrObject>()) {
                val symbol = psi.symbol as? KaNamedClassSymbol ?: continue
                checkUnsupportedAnnotations(psi, symbol, problems)
                symbol.annotations[MODULE].firstOrNull()?.let { annotation ->
                    moduleOf(psi, symbol, annotation, file, problems)?.let(modules::add)
                }
                val single = symbol.annotations[SINGLE].firstOrNull()
                val factory = symbol.annotations[FACTORY].firstOrNull()
                if (single != null && factory != null) {
                    problems += Unsupported("@Single と @Factory を同じクラスに付けることはできない", psi)
                } else if (single != null || factory != null) {
                    definitionOf(psi, symbol, (single ?: factory)!!, if (single != null) "single" else "factory", file, problems)
                        ?.let(definitions::add)
                }
            }
        }
        // 上流と同じ: 定義は最初に受け入れるモジュールへ入る。順序を安定させるためモジュールは (パッケージ, 名前) の順
        val ordered = modules.sortedBy { "${it.packageName}.${it.name}" }
        definitions.forEach { definition ->
            val owner = ordered.firstOrNull { it.accepts(definition.packageName) }
            owner?.definitions?.add(definition)
        }
        return ordered
    }

    private fun KaSession.moduleOf(
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        annotation: KaAnnotation,
        file: KtFile,
        problems: MutableList<Unsupported>,
    ): ModuleInfo? {
        val classId = symbol.classId!!
        if (classId.isNestedClass) {
            problems += Unsupported("Koin の Native 版は入れ子のクラスの @Module に対応していない（ADR-079）", psi)
            return null
        }
        val unknown = annotation.arguments.map { it.name.asString() } - setOf("includes", "createdAtStart")
        if (unknown.isNotEmpty()) {
            problems += Unsupported("Koin の Native 版は @Module の引数 ${unknown.joinToString()} に対応していない（ADR-079）", psi)
            return null
        }
        if (psi.declarations.any { member -> member.annotationEntries.any { it.shortName?.asString() in setOf("Single", "Factory") } }) {
            problems += Unsupported("Koin の Native 版は @Module のクラスの関数に付けた定義に対応していない（ADR-079）", psi)
            return null
        }
        val scans =
            symbol.annotations[COMPONENT_SCAN].firstOrNull()?.let { scan ->
                val values = argumentValues(scan, "value").mapNotNull { (it as? KaAnnotationValue.ConstantValue)?.value?.value as? String }
                values.ifEmpty { listOf("") }.map { it.trim() }
            } ?: emptyList()
        val includes =
            argumentValues(annotation, "includes").mapNotNull { value ->
                val included = ((value as? KaAnnotationValue.ClassLiteralValue)?.type as? KaClassType)?.symbol as? KaNamedClassSymbol
                included?.classId?.let { id ->
                    Include(
                        id.packageFqName.asString(),
                        id.shortClassName.asString(),
                        included.classKind == KaClassKind.OBJECT,
                    )
                }
            }
        return ModuleInfo(
            packageName = classId.packageFqName.asString(),
            name = classId.shortClassName.asString(),
            isObject = symbol.classKind == KaClassKind.OBJECT,
            isInternal = symbol.visibility == KaSymbolVisibility.INTERNAL,
            createdAtStart = booleanArgument(annotation, "createdAtStart"),
            scans = scans,
            includes = includes.sortedBy { "${it.packageName}.${it.name}" },
            file = file,
        )
    }

    private fun KaSession.definitionOf(
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        annotation: KaAnnotation,
        keyword: String,
        file: KtFile,
        problems: MutableList<Unsupported>,
    ): DefinitionInfo? {
        val classId = symbol.classId!!
        if (classId.isNestedClass) {
            problems += Unsupported("Koin の Native 版は入れ子のクラスの @Single・@Factory に対応していない（ADR-079）", psi)
            return null
        }
        val allowed = if (keyword == "single") setOf("binds", "createdAtStart") else setOf("binds")
        val unknown = annotation.arguments.map { it.name.asString() } - allowed
        if (unknown.isNotEmpty()) {
            problems +=
                Unsupported(
                    "Koin の Native 版は @${keyword.replaceFirstChar { it.uppercase() }} の引数 ${unknown.joinToString()} に対応していない（ADR-079）",
                    psi,
                )
            return null
        }
        val constructor = psi.primaryConstructor
        val parameters =
            constructor?.valueParameters.orEmpty().mapNotNull { parameter ->
                // 上流と同じ: 既定値のあるパラメータは注入せず、既定値に任せる
                if (parameter.hasDefaultValue()) null else parameterExpression(parameter, problems)
            }
        val declared =
            argumentValues(annotation, "binds").mapNotNull { value ->
                ((value as? KaAnnotationValue.ClassLiteralValue)?.type as? KaClassType)?.symbol as? KaNamedClassSymbol
            }
        val explicit = declared.isNotEmpty() && !(declared.size == 1 && declared.single().classId?.asFqNameString() == "kotlin.Unit")
        val bound = if (explicit) declared.map { it.classId!! } else symbol.superTypes.mapNotNull { (it as? KaClassType)?.classId }
        val bindings =
            bound
                .filter { it.shortClassName.asString() !in BLOCKED_BINDINGS }
                .map { id ->
                    "${if (id.packageFqName.isRoot) "" else "${id.packageFqName.asString()}."}${id.relativeClassName.asString()}::class"
                }
        return DefinitionInfo(
            keyword = keyword,
            packageName = classId.packageFqName.asString(),
            className = classId.shortClassName.asString(),
            createdAtStart = booleanArgument(annotation, "createdAtStart"),
            parameters = parameters,
            bindings = bindings,
            file = file,
        )
    }

    /** コンストラクタのパラメータ 1 つ → `名前=get()` など。 */
    private fun KaSession.parameterExpression(
        parameter: KtParameter,
        problems: MutableList<Unsupported>,
    ): String? {
        if (parameter.annotationEntries.isNotEmpty()) {
            problems += Unsupported("Koin の Native 版はコンストラクタのパラメータの注釈（@Named・@InjectedParam・@Property など）に対応していない（ADR-079）", parameter)
            return null
        }
        val type: KaType = parameter.symbol.returnType
        val name = parameter.name
        val classId = (type as? KaClassType)?.classId?.asFqNameString()
        val isNullable = type.isMarkedNullable
        val call =
            when {
                classId == "kotlin.collections.List" -> "getAll()"
                classId == "kotlin.Lazy" -> "inject()"
                isNullable -> "getOrNull()"
                else -> "get()"
            }
        return "$name=$call"
    }

    /** Koin の注釈のうち範囲外のもの（@Named・@KoinViewModel・@Scope など）が付いていたら error。 */
    private fun KaSession.checkUnsupportedAnnotations(
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        problems: MutableList<Unsupported>,
    ) {
        symbol.annotations
            .mapNotNull { it.classId }
            .filter { it.packageFqName.asString() == KOIN_ANNOTATION_PACKAGE && it !in SUPPORTED }
            .forEach { problems += Unsupported("Koin の Native 版は @${it.relativeClassName} に対応していない（ADR-079）", psi) }
    }

    private fun argumentValues(
        annotation: KaAnnotation,
        name: String,
    ): List<KaAnnotationValue> {
        val value = annotation.arguments.firstOrNull { it.name.asString() == name }?.expression ?: return emptyList()
        return if (value is KaAnnotationValue.ArrayValue) value.values.toList() else listOf(value)
    }

    private fun booleanArgument(
        annotation: KaAnnotation,
        name: String,
    ): Boolean = (argumentValues(annotation, name).firstOrNull() as? KaAnnotationValue.ConstantValue)?.value?.value as? Boolean ?: false

    /** 上流の ModuleWriter・DefinitionWriter と同じ形の `module { }` を書く。 */
    private fun render(module: ModuleInfo): String {
        val visibility = if (module.isInternal) "internal " else "public "
        val field = "${module.packageName.replace('.', '_')}_${module.name}"
        val path = if (module.packageName.isEmpty()) module.name else "${module.packageName}.${module.name}"
        val createdAtStart = if (module.createdAtStart) "(createdAtStart=true)" else ""
        return buildString {
            append("package $generationPackage\n\n")
            append("import org.koin.core.module.Module\n")
            append("import org.koin.dsl.*\n\n\n")
            append("${visibility}val $field : Module get() = module$createdAtStart {\n")
            if (module.includes.isNotEmpty()) {
                append(
                    module.includes.joinToString(",\n\t\t", "\tincludes(", ")\n") {
                        val prefix = if (it.packageName.isEmpty()) it.name else "${it.packageName}.${it.name}"
                        "$prefix${if (it.isObject) "" else "()"}.module"
                    },
                )
            }
            module.definitions.sortedBy { it.packageName + it.className }.forEach { definition ->
                val createAtStart = if (definition.keyword == "single" && definition.createdAtStart) "createdAtStart=true" else ""
                val constructor = definition.parameters.joinToString(",", "(", ")")
                val binds =
                    when (definition.bindings.size) {
                        0 -> ""
                        1 -> "bind(${definition.bindings.single()})"
                        else -> definition.bindings.joinToString(",", "binds(arrayOf(", "))")
                    }
                append("\t${definition.keyword}($createAtStart) { _ -> ${definition.qualifiedName}$constructor} $binds\n")
            }
            append("}\n")
            append("${visibility}val $path.module : org.koin.core.module.Module get() = $field\n")
        }
    }
}
