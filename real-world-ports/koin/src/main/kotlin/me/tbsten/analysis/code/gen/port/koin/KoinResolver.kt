package me.tbsten.analysis.code.gen.port.koin

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.lexer.KtModifierKeywordToken
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtStringTemplateExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

// 参考: KSP の Resolver（getSymbolsWithAnnotation・validate・getClassDeclarationByName・getDeclarationsFromPackage）
//   上流の Processor は KSP の Resolver から宣言を取り、型や注釈の引数を読む。ここは、その読み取りを AA（[session]）で行って
//   [KoinClass] などの値にしておく。値は `analyze { }` の外でも読める（シンボルは持たない）が、シンボルから Pointer を作る
//   [KoinAnnotated.symbol] だけは session の中で使うこと

/** Koin の注釈の引数の既定値（KSP の `KSAnnotation.arguments` は、書かなかった引数も既定値つきで返す）。 */
private val ANNOTATION_DEFAULTS: Map<String, List<Pair<String, () -> Any?>>> =
    run {
        // `Unit::class` が既定値の引数は null にしておき、KoinResolver.defaultUnit で型の値にする
        val unit: () -> Any? = { null }
        mapOf(
            "org.koin.core.annotation.Single" to listOf("binds" to unit, "createdAtStart" to { false }),
            "org.koin.core.annotation.Singleton" to listOf("binds" to unit, "createdAtStart" to { false }),
            "org.koin.core.annotation.Factory" to listOf("binds" to unit),
            "org.koin.core.annotation.Scope" to listOf("value" to unit, "name" to { "" }),
            "org.koin.core.annotation.Scoped" to listOf("binds" to unit),
            "org.koin.core.annotation.ScopeId" to listOf("value" to unit, "name" to { "" }),
            "org.koin.core.annotation.Named" to listOf("value" to { "" }, "type" to unit),
            "org.koin.core.annotation.Qualifier" to listOf("value" to unit, "name" to { "" }),
            "org.koin.core.annotation.Module" to listOf("includes" to { ArrayList<Any?>() }, "createdAtStart" to { false }),
            "org.koin.core.annotation.ComponentScan" to listOf("value" to { ArrayList<Any?>() }),
            "org.koin.core.annotation.Configuration" to listOf("value" to { ArrayList<Any?>() }),
            "org.koin.core.annotation.KoinApplication" to listOf("configurations" to { ArrayList<Any?>() }, "modules" to unit),
            "org.koin.android.annotation.KoinViewModel" to listOf("binds" to { ArrayList<Any?>() }),
            "org.koin.android.annotation.KoinWorker" to listOf("binds" to { ArrayList<Any?>() }),
            "org.koin.meta.annotations.ExternalDefinition" to listOf("value" to { "" }),
            "org.koin.meta.annotations.MetaDefinition" to
                listOf(
                    "value" to { "" },
                    "moduleTagId" to { "" },
                    "dependencies" to { ArrayList<Any?>() },
                    "binds" to { ArrayList<Any?>() },
                    "qualifier" to { "" },
                    "scope" to { "" },
                ),
            "org.koin.meta.annotations.MetaModule" to
                listOf(
                    "value" to { "" },
                    "id" to { "" },
                    "includes" to { ArrayList<Any?>() },
                    "configurations" to { ArrayList<Any?>() },
                    "isObject" to { false },
                ),
            "org.koin.meta.annotations.MetaApplication" to
                listOf("value" to { "" }, "includes" to { ArrayList<Any?>() }, "configurations" to { ArrayList<Any?>() }),
        )
    }

/** 既定値が `Unit::class` の引数（binds・value・modules・type）。 */
private val UNIT_DEFAULT_ARGUMENTS = setOf("binds", "value", "modules", "type")

internal class KoinResolver(
    private val session: KaSession,
    private val files: List<KtFile>,
) {
    private val unitType: KoinType by lazy {
        KoinType(KoinDeclaration("kotlin", "Unit", "kotlin.Unit"))
    }

    /** このラウンドで見る宣言（クラス・関数・プロパティ）を、ファイルの順・宣言の順（クラス → そのメンバ）に並べたもの。 */
    val annotated: List<KoinAnnotated> by lazy {
        buildList {
            for (file in files) {
                for (declaration in file.declarations) collect(declaration, null, this)
            }
        }
    }

    /** KSP の `getSymbolsWithAnnotation(annotationName)`。 */
    fun getSymbolsWithAnnotation(annotationName: String): List<KoinAnnotated> =
        annotated.filter { a -> a.annotations.any { it.qualifiedName == annotationName } }

    /** KSP の `getClassDeclarationByName`。ソースにもライブラリにもあるクラスを引く。 */
    fun getClassDeclarationByName(name: String): KoinResolvedDeclaration? =
        with(session) {
            val classId = classIdOf(name) ?: return null
            val symbol = findClass(classId) ?: return null
            val declaration = declarationOf(symbol)
            KoinResolvedDeclaration(declaration, symbol.annotations.map { annotationOf(it, null, declaration) })
        }

    /** KSP の `getPropertyDeclarationByName(name, includeTopLevel = true)`。 */
    fun getPropertyDeclarationByName(name: String): KoinResolvedDeclaration? =
        with(session) {
            val packageName = name.substringBeforeLast('.', "")
            val simpleName = name.substringAfterLast('.')
            val symbol =
                findTopLevelCallables(FqName(packageName), Name.identifier(simpleName)).filterIsInstance<KaPropertySymbol>().firstOrNull()
                    ?: return null
            val declaration = KoinDeclaration(packageName, simpleName, name)
            KoinResolvedDeclaration(declaration, symbol.annotations.map { annotationOf(it, null, declaration) })
        }

    /** KSP の `getDeclarationsFromPackage`（ソースとライブラリの、そのパッケージのクラスと関数・プロパティ）。 */
    fun getDeclarationsFromPackage(packageName: String): List<KoinResolvedDeclaration> =
        with(session) {
            val packageSymbol = findPackage(FqName(packageName)) ?: return emptyList()
            val scope = packageSymbol.packageScope
            val result = mutableListOf<KoinResolvedDeclaration>()
            scope.classifiers.filterIsInstance<KaNamedClassSymbol>().forEach { symbol ->
                val declaration = declarationOf(symbol)
                result += KoinResolvedDeclaration(declaration, symbol.annotations.map { annotationOf(it, null, declaration) })
            }
            scope.callables.forEach { symbol ->
                val name =
                    (symbol as? KaFunctionSymbol)?.let { (it as? org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol)?.name }
                        ?: (symbol as? KaPropertySymbol)?.name
                if (name != null) {
                    val simpleName = name.asString()
                    val declaration =
                        KoinDeclaration(packageName, simpleName, if (packageName.isEmpty()) simpleName else "$packageName.$simpleName")
                    result += KoinResolvedDeclaration(declaration, symbol.annotations.map { annotationOf(it, null, declaration) })
                }
            }
            result
        }

    /** 完全修飾名（`pkg.Outer.Inner` ではなく、`pkg.Name`）からクラスを引く（KSP の `getClassDeclarationByName(getKSNameFromString(name))`）。 */
    fun findClassByName(name: String): KoinClass? {
        val classId = classIdOf(name) ?: return null
        return with(session) {
            val symbol = findClass(classId) as? KaNamedClassSymbol ?: return null
            val psi = symbol.psi as? KtClassOrObject
            if (psi != null) buildClass(psi, symbol) else null
        }
    }

    private fun classIdOf(name: String): ClassId? {
        val packageName = name.substringBeforeLast('.', "")
        val simpleName = name.substringAfterLast('.')
        if (simpleName.isEmpty()) return null
        return ClassId(FqName(packageName), Name.identifier(simpleName))
    }

    // ---- 宣言の収集 ----

    private fun collect(
        declaration: KtDeclaration,
        parentClass: KoinDeclaration?,
        out: MutableList<KoinAnnotated>,
    ) {
        when (declaration) {
            is KtClassOrObject -> {
                val symbol =
                    with(session) { (declaration.symbol as? KaNamedClassSymbol) } ?: return
                val cls = buildClass(declaration, symbol)
                out += cls
                declaration.primaryConstructor?.let { ctor ->
                    if (ctor.annotationEntries.isNotEmpty()) buildConstructor(ctor, cls.declaration, cls)?.let(out::add)
                }
                for (member in declaration.declarations) collect(member, cls.declaration, out)
            }
            is KtSecondaryConstructor -> {
                val owner = declaration.getContainingClassOrObject()
                val ownerSymbol = with(session) { owner.symbol as? KaNamedClassSymbol } ?: return
                val ownerDeclaration = declarationOfClass(ownerSymbol)
                buildConstructor(declaration, ownerDeclaration, null)?.let(out::add)
            }
            is KtNamedFunction -> buildFunction(declaration, parentClass)?.let(out::add)
            is KtProperty -> buildProperty(declaration)?.let(out::add)
            else -> Unit
        }
    }

    private fun modifiersOf(psi: KtDeclaration): List<String> =
        psi.modifierList
            ?.node
            ?.getChildren(null)
            ?.filter { it.elementType is KtModifierKeywordToken }
            ?.map { it.text }
            .orEmpty()

    private fun declarationOfClass(symbol: KaClassLikeSymbol): KoinDeclaration = with(session) { declarationOf(symbol) }

    private fun classOf(psi: KtClassOrObject): KoinClass? =
        with(session) { (psi.symbol as? KaNamedClassSymbol)?.let { buildClass(psi, it) } }

    private val classCache = HashMap<KtClassOrObject, KoinClass>()
    private val functionCache = HashMap<KtDeclaration, KoinFunction?>()

    private fun buildClass(
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
    ): KoinClass =
        classCache.getOrPut(psi) {
            with(session) {
                val declaration = declarationOf(symbol)
                val (annotations, resolved) = annotationsOf(psi, symbol.annotations, declaration)
                val primary = psi.primaryConstructor
                val parameters =
                    primary?.let { ctor ->
                        parametersOf(ctor.valueParameters, ctor.symbol.valueParameters)
                    }
                val superTypes = symbol.superTypes.map { koinType(it) }
                val valid =
                    resolved && symbol.superTypes.none { typeHasError(it) } && membersValid(psi, parameters)
                KoinClass(
                    declaration = declaration,
                    annotations = annotations,
                    psi = psi,
                    symbol = symbol,
                    isValid = valid,
                    isObject = symbol.classKind == KaClassKind.OBJECT,
                    visibility = visibilityOf(symbol.visibility),
                    superTypes = superTypes,
                    primaryConstructorParameters = parameters,
                    allFunctionsProvider = { allFunctionsOf(symbol, declaration) },
                )
            }
        }

    /** KSP の `validate()` がクラスのメンバを見る範囲: 入れ子のクラス・関数の宣言（戻り値・引数・注釈）・プロパティの型と注釈。本体は見ない。 */
    private fun KaSession.membersValid(
        psi: KtClassOrObject,
        primaryParameters: List<KoinParameter>?,
    ): Boolean {
        if (primaryParameters != null && !parametersValid(psi.primaryConstructor?.valueParameters.orEmpty())) return false
        return psi.declarations.all { member ->
            when (member) {
                is KtClassOrObject -> (member.symbol as? KaNamedClassSymbol)?.let { buildClass(member, it).isValid } ?: true
                is KtNamedFunction -> functionDeclarationValid(member)
                is KtSecondaryConstructor -> functionDeclarationValid(member)
                is KtProperty -> propertyDeclarationValid(member)
                else -> true
            }
        }
    }

    private fun KaSession.parametersValid(parameters: List<KtParameter>): Boolean =
        parameters.all { parameter ->
            val symbol = parameter.symbol
            annotationsOf(parameter, symbol.annotations, null).second && !typeHasError(symbol.returnType)
        }

    private fun KaSession.functionDeclarationValid(psi: KtDeclaration): Boolean {
        val (symbolAnnotations, returnType, parameters) =
            when (psi) {
                is KtNamedFunction -> {
                    val symbol = psi.symbol
                    Triple(symbol.annotations, symbol.returnType, psi.valueParameters)
                }
                is KtConstructor<*> -> {
                    val symbol = psi.symbol
                    Triple(symbol.annotations, null, psi.valueParameters)
                }
                else -> return true
            }
        if (!annotationsOf(psi as KtAnnotated, symbolAnnotations, null).second) return false
        if (returnType != null && typeHasError(returnType)) return false
        return parametersValid(parameters)
    }

    private fun KaSession.propertyDeclarationValid(psi: KtProperty): Boolean {
        val symbol = psi.symbol
        val all = symbol.annotations + (symbol as? KaPropertySymbol)?.backingFieldSymbol?.annotations.orEmpty()
        return annotationsOf(psi, all, null).second && !typeHasError(symbol.returnType)
    }

    private fun buildConstructor(
        psi: KtConstructor<*>,
        owner: KoinDeclaration,
        ownerClass: KoinClass?,
    ): KoinFunction? =
        functionCache.getOrPut(psi) {
            with(session) {
                val symbol = psi.symbol
                val declaration =
                    KoinDeclaration(owner.packageName, "<init>", owner.qualifiedName?.let { "$it.<init>" }, owner)
                val (annotations, resolved) = annotationsOf(psi, symbol.annotations, declaration)
                val parameters = parametersOf(psi.valueParameters, symbol.valueParameters)
                val valid = resolved && functionDeclarationValid(psi)
                KoinFunction(
                    declaration = declaration,
                    annotations = annotations,
                    psi = psi,
                    symbol = symbol,
                    isValid = valid && (ownerClass?.isValid ?: true),
                    returnType = KoinType(owner),
                    modifiers = modifiersOf(psi),
                    parameters = parameters,
                    parentProvider = { ownerClass ?: classOf(psi.getContainingClassOrObject()) },
                )
            }
        }

    private fun buildFunction(
        psi: KtNamedFunction,
        parentClass: KoinDeclaration?,
    ): KoinFunction? =
        functionCache.getOrPut(psi) {
            with(session) {
                val symbol = psi.symbol as? org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol ?: return@getOrPut null
                val packageName = psi.containingKtFile.packageFqName.asString()
                val name = symbol.name.asString()
                val qualified =
                    if (parentClass !=
                        null
                    ) {
                        "${parentClass.qualifiedName}.$name"
                    } else if (packageName.isEmpty()) {
                        name
                    } else {
                        "$packageName.$name"
                    }
                val declaration =
                    KoinDeclaration(packageName, name, qualified, parentClass, symbol.isExpect, symbol.isActual)
                val (annotations, resolved) = annotationsOf(psi, symbol.annotations, declaration)
                val parameters = parametersOf(psi.valueParameters, symbol.valueParameters)
                KoinFunction(
                    declaration = declaration,
                    annotations = annotations,
                    psi = psi,
                    symbol = symbol,
                    isValid = resolved && functionDeclarationValid(psi),
                    returnType = koinType(symbol.returnType),
                    modifiers = modifiersOf(psi),
                    parameters = parameters,
                    parentProvider = { psi.containingClassOrObject?.let(::classOf) },
                )
            }
        }

    private fun buildProperty(psi: KtProperty): KoinProperty? =
        with(session) {
            if (psi.isLocal) return null
            val symbol = psi.symbol
            val packageName = psi.containingKtFile.packageFqName.asString()
            val name = psi.name ?: return null
            val parent = psi.containingClassOrObject?.let { (it.symbol as? KaNamedClassSymbol)?.let(::declarationOfClass) }
            val qualified = parent?.let { "${it.qualifiedName}.$name" } ?: if (packageName.isEmpty()) name else "$packageName.$name"
            val declaration = KoinDeclaration(packageName, name, qualified, parent)
            val all = symbol.annotations + (symbol as? KaPropertySymbol)?.backingFieldSymbol?.annotations.orEmpty()
            val (annotations, _) = annotationsOf(psi, all, declaration)
            KoinProperty(declaration, annotations, psi, symbol, propertyDeclarationValid(psi))
        }

    private fun allFunctionsOf(
        symbol: KaNamedClassSymbol,
        owner: KoinDeclaration,
    ): List<KoinFunction> =
        with(session) {
            symbol.memberScope.callables
                .filterIsInstance<org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol>()
                .mapNotNull { function ->
                    val psi = function.psi as? KtNamedFunction ?: return@mapNotNull null
                    val parent =
                        psi.containingClassOrObject?.let { (it.symbol as? KaNamedClassSymbol)?.let(::declarationOfClass) } ?: owner
                    buildFunction(psi, parent)
                }.toList()
        }

    // ---- 型・注釈の変換 ----

    private fun KaSession.parametersOf(
        psi: List<KtParameter>,
        symbols: List<KaValueParameterSymbol>,
    ): List<KoinParameter> =
        psi.mapIndexed { index, parameter ->
            val symbol = symbols[index]
            KoinParameter(
                name = symbol.name.asString(),
                type = koinType(symbol.returnType),
                hasDefault = parameter.hasDefaultValue() || symbol.hasDefaultValue,
                annotations = annotationsOf(parameter, symbol.annotations, null).first,
            )
        }

    /**
     * PSI の注釈を書いた順に [KoinAnnotation] にする。解決できなかった注釈（クラスが無い）は `qualifiedName = null` で返し、
     * 2 つ目の値を false にする（KSP の `validate()` が false になる条件）。
     */
    private fun KaSession.annotationsOf(
        owner: KtAnnotated,
        symbolAnnotations: List<KaAnnotation>,
        parent: KoinDeclaration?,
    ): Pair<List<KoinAnnotation>, Boolean> {
        var resolved = true
        val result =
            owner.annotationEntries.map { entry ->
                val annotation = symbolAnnotations.firstOrNull { it.psi == entry }
                if (annotation?.classId == null) {
                    resolved = false
                    KoinAnnotation(entry.shortName?.asString() ?: entry.text, null, emptyList(), parent)
                } else {
                    // KSP の validate() は、注釈の引数の型（`X::class` の X）が解決できないときも false にする
                    if (annotation.arguments.any { valueHasError(it.expression) }) resolved = false
                    annotationOf(annotation, entry.shortName?.asString(), parent)
                }
            }
        return result to resolved
    }

    private fun KaSession.annotationOf(
        annotation: KaAnnotation,
        shortNameAsWritten: String?,
        parent: KoinDeclaration?,
    ): KoinAnnotation {
        val classId = annotation.classId
        val qualified = classId?.asFqNameString()
        val explicit = annotation.arguments.map { KoinArgument(it.name.asString(), convert(it.expression)) }
        val explicitNames = explicit.mapNotNull { it.name }.toSet()
        val defaults =
            ANNOTATION_DEFAULTS[qualified]
                ?.filter { it.first !in explicitNames }
                ?.map { (name, value) ->
                    KoinArgument(
                        name,
                        if (name in UNIT_DEFAULT_ARGUMENTS &&
                            value() == null
                        ) {
                            defaultUnit(qualified, name)
                        } else {
                            value()
                        },
                    )
                }
                ?: customDefaults(annotation, explicitNames)
        val annotationClass = classId?.let { findClass(it) }
        return KoinAnnotation(
            shortName = shortNameAsWritten ?: classId?.shortClassName?.asString() ?: "",
            qualifiedName = qualified,
            arguments = explicit + defaults,
            parent = parent,
            annotationTypeAnnotationNames =
                annotationClass?.annotations.orEmpty().mapNotNull { it.classId?.shortClassName?.asString() },
        )
    }

    /** `Unit::class` が既定値の引数（`Single.binds` など）。`binds` は配列、`Scope.value`・`Named.type`・`Qualifier.value` は単独の型。 */
    private fun defaultUnit(
        annotation: String?,
        argument: String,
    ): Any? {
        val arrayArguments =
            when (annotation) {
                "org.koin.core.annotation.KoinApplication" -> argument == "modules"
                else -> argument == "binds"
            }
        return if (arrayArguments) arrayListOf<Any?>(unitType) else unitType
    }

    /** Koin 以外の注釈（独自の @Qualifier など）の既定値。定数の既定値だけ読む。 */
    private fun KaSession.customDefaults(
        annotation: KaAnnotation,
        explicitNames: Set<String>,
    ): List<KoinArgument> {
        val constructor = annotation.constructorSymbol ?: return emptyList()
        return constructor.valueParameters.mapNotNull { parameter ->
            val name = parameter.name.asString()
            if (name in explicitNames || !parameter.hasDefaultValue) return@mapNotNull null
            val expression = (parameter.psi as? KtParameter)?.defaultValue ?: return@mapNotNull null
            val value: Any? =
                when (expression) {
                    is KtStringTemplateExpression -> expression.entries.joinToString("") { it.text }
                    else ->
                        when (expression.text) {
                            "true" -> true
                            "false" -> false
                            else -> expression.text.toIntOrNull() ?: return@mapNotNull null
                        }
                }
            KoinArgument(name, value)
        }
    }

    private fun valueHasError(value: KaAnnotationValue): Boolean =
        when (value) {
            is KaAnnotationValue.ClassLiteralValue -> typeHasError(value.type)
            is KaAnnotationValue.ArrayValue -> value.values.any { valueHasError(it) }
            is KaAnnotationValue.NestedAnnotationValue -> value.annotation.arguments.any { valueHasError(it.expression) }
            else -> false
        }

    private fun KaSession.convert(value: KaAnnotationValue): Any? =
        when (value) {
            is KaAnnotationValue.ConstantValue -> value.value.value
            is KaAnnotationValue.ClassLiteralValue -> koinType(value.type)
            is KaAnnotationValue.ArrayValue -> ArrayList(value.values.map { convert(it) })
            is KaAnnotationValue.EnumEntryValue -> value.callableId?.toString()
            is KaAnnotationValue.NestedAnnotationValue -> annotationOf(value.annotation, null, null)
            else -> null
        }

    fun KaSession.koinType(type: KaType): KoinType {
        if (type is KaErrorType) return KoinType(KoinDeclaration("", "<Error type>", null), emptyList(), true)
        val nullable = type.isMarkedNullable
        if (type is KaTypeParameterType) {
            return KoinType(KoinDeclaration("", type.name.asString(), null), emptyList(), nullable)
        }
        // 型エイリアスは、KSP と同じく別名のまま（展開しない）
        val classType = type.abbreviation ?: type as? KaClassType
        if (classType == null) return KoinType(KoinDeclaration("", type.toString(), null), emptyList(), nullable)
        val declaration = declarationOf(classType.symbol, classType.classId)
        val arguments = classType.typeArguments.map { KoinTypeArgument(it.type?.let { argument -> koinType(argument) }) }
        return KoinType(declaration, arguments, nullable)
    }

    private fun KaSession.declarationOf(
        symbol: KaClassLikeSymbol,
        classId: ClassId? = symbol.classId,
    ): KoinDeclaration {
        val id = classId ?: return KoinDeclaration("", symbol.toString(), null)
        val declaration = symbol as? KaDeclarationSymbol
        return declarationOf(id, declaration?.isExpect ?: false, declaration?.isActual ?: false)
    }

    private fun declarationOf(
        classId: ClassId,
        isExpect: Boolean,
        isActual: Boolean,
    ): KoinDeclaration =
        KoinDeclaration(
            packageName = classId.packageFqName.asString(),
            simpleName = classId.shortClassName.asString(),
            qualifiedName = classId.asFqNameString(),
            parentDeclaration = classId.outerClassId?.let { declarationOf(it, false, false) },
            isExpect = isExpect,
            isActual = isActual,
        )

    private fun typeHasError(type: KaType): Boolean =
        type is KaErrorType || (type is KaClassType && type.typeArguments.any { it.type?.let(::typeHasError) == true })

    private fun visibilityOf(visibility: KaSymbolVisibility): Visibility =
        when (visibility) {
            KaSymbolVisibility.PUBLIC -> Visibility.PUBLIC
            KaSymbolVisibility.PROTECTED -> Visibility.PROTECTED
            KaSymbolVisibility.PRIVATE -> Visibility.PRIVATE
            KaSymbolVisibility.INTERNAL -> Visibility.INTERNAL
            KaSymbolVisibility.LOCAL -> Visibility.LOCAL
            else -> Visibility.PUBLIC
        }
}
