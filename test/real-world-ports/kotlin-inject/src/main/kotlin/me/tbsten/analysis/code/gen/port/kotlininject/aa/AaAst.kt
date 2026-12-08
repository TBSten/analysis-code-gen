package me.tbsten.analysis.code.gen.port.kotlininject.aa

import com.intellij.psi.PsiElement
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STAR
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.tags.TypeAliasTag
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstAnnotated
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstAnnotation
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstBasicElement
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstClass
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstConstructor
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstElement
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstFunction
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstHasModifiers
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstMember
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstParam
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstProperty
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstProvider
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstType
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstVisibility
import me.tbsten.analysis.code.gen.port.kotlininject.ast.Messenger
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.KaCapturedType
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaDefinitelyNotNullType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.types.Variance
import kotlin.reflect.KClass
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget as UseSite

// 参考: 上流 kotlin-inject の ast/ksp（KSAst.kt・KSUtil.kt）。上流の生成層（core・ast）は `Ast*` の抽象にだけ触れるので、
//   KSP の Resolver が返す宣言と型の読み取りを、ここで AA（[session]）による実装に置き換える。KotlinPoet の型名は
//   kotlinpoet-ksp の代わりに自分で組む。値は `analyze { }` の中でだけ使う（シンボルを持つ）。

/** 宣言や注釈から、ログに出す PSI を取る。 */
internal interface AaElement {
    val psi: PsiElement?
}

internal class AaAstProvider(
    val session: KaSession,
    private val logger: CodegenLogger,
) : AstProvider {
    override val messenger: Messenger =
        object : Messenger {
            override fun warn(
                message: String,
                element: AstElement?,
            ) = logger.warn(message, (element as? AaElement)?.psi)

            override fun error(
                message: String,
                element: AstElement?,
            ) = logger.error(message, (element as? AaElement)?.psi)
        }

    fun classOf(symbol: KaClassSymbol): AaClass = AaClass(this, symbol)

    fun classOf(psi: KtClassOrObject): AaClass? = with(session) { (psi.symbol as? KaClassSymbol)?.let(::classOf) }

    fun functionOf(symbol: KaNamedFunctionSymbol): AaFunction = AaFunction(this, symbol)

    override fun findFunctions(
        packageName: String,
        functionName: String,
    ): Sequence<AstFunction> =
        with(session) {
            findTopLevelCallables(FqName(packageName), Name.identifier(functionName))
                .filterIsInstance<KaNamedFunctionSymbol>()
                .map { AaFunction(this@AaAstProvider, it) }
                .toList()
                .asSequence()
        }

    override fun declaredTypeOf(
        klass: KClass<*>,
        vararg astTypes: AstType,
    ): AstType =
        with(session) {
            val classId = ClassId.topLevel(FqName(klass.qualifiedName!!))
            val type =
                typeCreator.classType(classId) {
                    astTypes.forEach { typeArgument(Variance.INVARIANT, (it as AaType).type) }
                }
            AaType(this@AaAstProvider, type)
        }

    override fun AstElement.toTrace(): String {
        val element = (this as? AaElement)?.psi ?: return toString()
        val file = element.containingFile
        val path = file?.virtualFile?.path ?: file?.name
        val line =
            file
                ?.viewProvider
                ?.document
                ?.getLineNumber(element.textOffset)
                ?.plus(1)
        return if (path != null && line != null) "$path:$line: $this" else toString()
    }

    // 生成物の「元になったファイル」は、Dependencies で表す（上流の addOriginatingKSFile の代わり）
    override fun FunSpec.Builder.addOriginatingElement(element: AstFunction): FunSpec.Builder = this

    override fun TypeSpec.Builder.addOriginatingElement(element: AstClass): TypeSpec.Builder = this
}

// ---- 注釈 ----

private fun hasName(
    annotation: KaAnnotation,
    packageName: String,
    simpleName: String,
): Boolean {
    val id = annotation.classId ?: return false
    return id.packageFqName.asString() == packageName && id.shortClassName.asString() == simpleName
}

private fun AaAstProvider.annotationsAnnotatedWith(
    annotations: List<KaAnnotation>,
    packageName: String,
    simpleName: String,
): Sequence<AstAnnotation> =
    annotations
        .asSequence()
        .filter { annotation ->
            val classId = annotation.classId ?: return@filter false
            with(session) { findClass(classId)?.annotations.orEmpty().any { hasName(it, packageName, simpleName) } }
        }.map { AaAnnotation(this, it) }

/** `@get:Provides` のように、プロパティは getter の注釈も見る。 */
internal interface AaAnnotated : AstAnnotated, AaElement {
    val provider: AaAstProvider

    /** この宣言の注釈（`hasAnnotation` などの対象）。 */
    val annotationList: List<KaAnnotation>

    override fun hasAnnotation(
        packageName: String,
        simpleName: String,
    ): Boolean = annotationList.any { hasName(it, packageName, simpleName) }

    override fun annotation(
        packageName: String,
        simpleName: String,
    ): AstAnnotation? = annotationList.firstOrNull { hasName(it, packageName, simpleName) }?.let { AaAnnotation(provider, it) }

    override fun annotationsAnnotatedWith(
        packageName: String,
        simpleName: String,
    ): Sequence<AstAnnotation> = provider.annotationsAnnotatedWith(annotationList, packageName, simpleName)
}

internal interface AaHasModifiers : AstHasModifiers {
    val declarationSymbol: KaDeclarationSymbol

    override val visibility: AstVisibility
        get() =
            when (declarationSymbol.visibility) {
                KaSymbolVisibility.PRIVATE -> AstVisibility.PRIVATE
                KaSymbolVisibility.PROTECTED -> AstVisibility.PROTECTED
                KaSymbolVisibility.INTERNAL -> AstVisibility.INTERNAL
                else -> AstVisibility.PUBLIC
            }

    override val isAbstract: Boolean get() = declarationSymbol.modality == KaSymbolModality.ABSTRACT
    override val isActual: Boolean get() = declarationSymbol.isActual
    override val isExpect: Boolean get() = declarationSymbol.isExpect
}

private class AaAnnotation(
    private val provider: AaAstProvider,
    val annotation: KaAnnotation,
) : AstAnnotation(),
    AaElement {
    override val psi: PsiElement? get() = annotation.psi

    override val type: AstType
        get() =
            with(provider.session) {
                val classId = annotation.classId
                if (classId == null) {
                    AaType(provider, builtinTypes.nothing)
                } else {
                    AaType(provider, typeCreator.classType(classId) {})
                }
            }

    /** 引数を、比べられる値にしたもの（定数・型の名前・列挙子・配列・入れ子の注釈）。 */
    private fun keyOf(value: KaAnnotationValue): Any? =
        when (value) {
            is KaAnnotationValue.ConstantValue -> value.value.value
            is KaAnnotationValue.ClassLiteralValue -> "${value.classId?.asFqNameString()}::class"
            is KaAnnotationValue.EnumEntryValue -> value.callableId?.toString()
            is KaAnnotationValue.ArrayValue -> value.values.map(::keyOf)
            is KaAnnotationValue.NestedAnnotationValue -> AaAnnotation(provider, value.annotation).toString()
            else -> value.toString()
        }

    override fun toAnnotationSpec(): AnnotationSpec =
        with(provider.session) {
            val className = classNameOf(annotation.classId ?: error("unresolved annotation: ${annotation.psi?.text}"))
            val builder = AnnotationSpec.builder(className)
            annotation.useSiteTarget?.let { target -> builder.useSiteTarget(target.toKotlinPoetTarget()) }
            for (argument in annotation.arguments) {
                builder.addMember(CodeBlock.of("%L = %L", argument.name.asString(), codeOf(argument.expression)))
            }
            builder.build()
        }

    private fun org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget.toKotlinPoetTarget(): AnnotationSpec.UseSiteTarget =
        when (this) {
            UseSite.FILE -> AnnotationSpec.UseSiteTarget.FILE
            UseSite.PROPERTY -> AnnotationSpec.UseSiteTarget.PROPERTY
            UseSite.FIELD -> AnnotationSpec.UseSiteTarget.FIELD
            UseSite.PROPERTY_GETTER -> AnnotationSpec.UseSiteTarget.GET
            UseSite.PROPERTY_SETTER -> AnnotationSpec.UseSiteTarget.SET
            UseSite.RECEIVER -> AnnotationSpec.UseSiteTarget.RECEIVER
            UseSite.CONSTRUCTOR_PARAMETER -> AnnotationSpec.UseSiteTarget.PARAM
            UseSite.SETTER_PARAMETER -> AnnotationSpec.UseSiteTarget.SETPARAM
            UseSite.PROPERTY_DELEGATE_FIELD -> AnnotationSpec.UseSiteTarget.DELEGATE
            else -> AnnotationSpec.UseSiteTarget.FIELD
        }

    private fun KaSession.codeOf(value: KaAnnotationValue): CodeBlock =
        when (value) {
            is KaAnnotationValue.ConstantValue ->
                when (val constant = value.value.value) {
                    is String -> CodeBlock.of("%S", constant)
                    is Char -> CodeBlock.of("%L", "'${constant.toString().replace("\\", "\\\\").replace("'", "\\'")}'")
                    is Long -> CodeBlock.of("%LL", constant)
                    is Float -> CodeBlock.of("%Lf", constant)
                    is UInt -> CodeBlock.of("%Lu", constant)
                    is ULong -> CodeBlock.of("%LuL", constant)
                    else -> CodeBlock.of("%L", constant)
                }
            is KaAnnotationValue.ClassLiteralValue -> CodeBlock.of("%T::class", typeNameOf(value.type))
            is KaAnnotationValue.EnumEntryValue -> {
                val id = value.callableId
                val enumClass = id?.classId
                if (enumClass != null) {
                    CodeBlock.of("%T.%L", classNameOf(enumClass), id.callableName.asString())
                } else {
                    CodeBlock.of("%L", id.toString())
                }
            }
            is KaAnnotationValue.ArrayValue ->
                CodeBlock.of("[%L]", value.values.map { codeOf(it) }.joinToCode())
            is KaAnnotationValue.NestedAnnotationValue ->
                CodeBlock.of("%L", AaAnnotation(provider, value.annotation).toAnnotationSpec().toString().removePrefix("@"))
            else -> CodeBlock.of("%L", value.toString())
        }

    private fun List<CodeBlock>.joinToCode(): CodeBlock =
        CodeBlock
            .builder()
            .apply {
                forEachIndexed { i, c ->
                    if (i >
                        0
                    ) {
                        add(", ")
                    }
                    ; add(c)
                }
            }.build()

    override fun argument(name: String): Any? =
        annotation.arguments.firstOrNull { it.name.asString() == name }?.let { valueOf(it.expression) }

    private fun valueOf(value: KaAnnotationValue): Any? =
        when (value) {
            is KaAnnotationValue.ConstantValue -> value.value.value
            is KaAnnotationValue.ClassLiteralValue -> value.classId?.asFqNameString()
            is KaAnnotationValue.ArrayValue -> value.values.map(::valueOf)
            is KaAnnotationValue.EnumEntryValue -> value.callableId?.toString()
            else -> null
        }

    override fun equals(other: Any?): Boolean =
        other is AaAnnotation && annotation.classId == other.annotation.classId && keyArguments() == other.keyArguments()

    override fun hashCode(): Int = toString().hashCode()

    private fun keyArguments(): List<Pair<String, Any?>> =
        annotation.arguments
            .map {
                it.name.asString() to keyOf(it.expression)
            }.sortedBy { it.first }

    override fun toString(): String {
        val name = annotation.classId?.asFqNameString() ?: annotation.psi?.text.orEmpty()
        val args = keyArguments()
        return if (args.isEmpty()) "@$name" else "@$name(${args.joinToString(", ") { (n, v) -> "$n=$v" }})"
    }
}

// ---- クラス ----

internal class AaClass(
    override val provider: AaAstProvider,
    val symbol: KaClassSymbol,
) : AstClass(),
    AaAnnotated,
    AaHasModifiers {
    private val session get() = provider.session
    override val declarationSymbol: KaDeclarationSymbol get() = symbol
    override val psi: PsiElement? get() = symbol.psi
    override val annotationList: List<KaAnnotation> get() = symbol.annotations

    val psiFile: KtFile? get() = symbol.psi?.containingFile as? KtFile

    override val isJavaClass: Boolean
        get() =
            symbol.origin.let {
                it == org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin.JAVA_SOURCE ||
                    it == org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin.JAVA_LIBRARY
            }

    override val packageName: String get() =
        symbol.classId
            ?.packageFqName
            ?.asString()
            .orEmpty()

    override val containingFile: AstAnnotated?
        get() = psiFile?.let { AaFile(provider, it) }

    override val name: String get() =
        symbol.classId?.shortClassName?.asString()
            ?: (symbol as? KaNamedClassSymbol)?.name?.asString().orEmpty()

    override val isAbstract: Boolean
        get() = symbol.modality == KaSymbolModality.ABSTRACT || symbol.classKind == KaClassKind.INTERFACE

    override val isInterface: Boolean get() = symbol.classKind == KaClassKind.INTERFACE

    override val isObject: Boolean get() = symbol.classKind == KaClassKind.OBJECT || symbol.classKind == KaClassKind.COMPANION_OBJECT

    override val companion: AstClass?
        get() =
            with(session) {
                symbol.declaredMemberScope.classifiers
                    .filterIsInstance<KaNamedClassSymbol>()
                    .firstOrNull { it.classKind == KaClassKind.COMPANION_OBJECT }
                    ?.let { AaClass(provider, it) }
            }

    override val superTypes: Sequence<AstClass>
        get() =
            symbol.superTypes
                .mapNotNull { type -> ((type as? KaClassType)?.symbol as? KaClassSymbol)?.let { AaClass(provider, it) } }
                .asSequence()

    override val primaryConstructor: AstConstructor?
        get() =
            with(session) {
                symbol.declaredMemberScope.constructors
                    .firstOrNull { it.isPrimary }
                    ?.let { AaConstructor(provider, this@AaClass, it) }
            }

    override val constructors: Sequence<AstConstructor>
        get() =
            with(session) {
                symbol.declaredMemberScope.constructors
                    .map { AaConstructor(provider, this@AaClass, it) }
                    .toList()
                    .asSequence()
            }

    override val methods: List<AstMember> get() = declaredMembers(symbol)

    override val allMethods: List<AstMember>
        get() {
            // 上流の KSP 版と同じく、継承の鎖をたどって各クラスの宣言（コンストラクタ以外）を集める
            fun chain(klass: KaClassSymbol): Sequence<KaClassSymbol> =
                sequence {
                    yield(klass)
                    for (type in klass.superTypes) {
                        val parent = (type as? KaClassType)?.symbol as? KaClassSymbol ?: continue
                        yieldAll(chain(parent))
                    }
                }
            return chain(symbol).flatMap { declaredMembers(it) }.toList()
        }

    private fun declaredMembers(klass: KaClassSymbol): List<AstMember> =
        with(session) {
            klass.declaredMemberScope.callables
                .filter { it is KaNamedFunctionSymbol || it is KaPropertySymbol }
                // ソースの宣言の順（ライブラリの宣言は順を持たないので後ろ）
                .sortedBy { it.psi?.textOffset ?: Int.MAX_VALUE }
                .map<KaCallableSymbol, AstMember> {
                    when (it) {
                        is KaNamedFunctionSymbol -> AaFunction(provider, it)
                        else -> AaProperty(provider, it as KaPropertySymbol)
                    }
                }.toList()
        }

    override val outerClass: AstClass?
        get() =
            with(session) {
                if ((symbol as? KaNamedClassSymbol)?.isInner == true) {
                    (symbol.containingDeclaration as? KaClassSymbol)?.let { AaClass(provider, it) }
                } else {
                    null
                }
            }

    override val type: AstType
        get() =
            with(session) {
                AaType(provider, symbol.defaultTypeWithStarProjections)
            }

    override fun equals(other: Any?): Boolean {
        if (other !is AaClass) return false
        val id = symbol.classId
        return if (id != null) id == other.symbol.classId else symbol == other.symbol
    }

    override fun hashCode(): Int = symbol.classId?.hashCode() ?: symbol.hashCode()

    override fun toClassName(): ClassName = with(session) { classNameOf(symbol.classId ?: error("local class: $symbol")) }
}

/** `@file:OptIn` を読むためのファイル。 */
private class AaFile(
    override val provider: AaAstProvider,
    private val file: KtFile,
) : AaAnnotated {
    override val psi: PsiElement get() = file
    override val annotationList: List<KaAnnotation> get() = with(provider.session) { file.symbol.annotations }
}

private class AaConstructor(
    override val provider: AaAstProvider,
    private val parent: AaClass,
    val symbol: KaConstructorSymbol,
) : AstConstructor(parent),
    AaAnnotated {
    override val psi: PsiElement? get() = symbol.psi
    override val annotationList: List<KaAnnotation> get() = symbol.annotations

    override val parameters: List<AstParam>
        get() = symbol.valueParameters.map { AaParam(provider, parent, it) }

    override fun equals(other: Any?): Boolean = other is AaConstructor && symbol == other.symbol

    override fun hashCode(): Int = symbol.hashCode()
}

// ---- 関数・プロパティ ----

private fun AaAstProvider.overrides(
    left: KaCallableSymbol,
    right: KaCallableSymbol,
): Boolean =
    with(session) {
        fun KaCallableSymbol.original(): KaCallableSymbol = fakeOverrideOriginal
        val target = right.original()
        left.allOverriddenSymbols.any { it == right || it.original() == target }
    }

private fun AaAstProvider.signatureEquals(
    left: KaCallableSymbol,
    right: KaCallableSymbol,
): Boolean {
    fun keyOf(type: KaType?): String? = type?.let { AaType(this, it).key() }
    val leftParams = (left as? KaNamedFunctionSymbol)?.valueParameters.orEmpty()
    val rightParams = (right as? KaNamedFunctionSymbol)?.valueParameters.orEmpty()
    return keyOf(left.returnType) == keyOf(right.returnType) &&
        keyOf(left.receiverParameter?.returnType) == keyOf(right.receiverParameter?.returnType) &&
        leftParams.size == rightParams.size &&
        leftParams.map { keyOf(it.returnType) } == rightParams.map { keyOf(it.returnType) }
}

/** 型引数を持たない（型パラメータを含まない）型。 */
private fun KaType.isConcrete(): Boolean =
    when (this) {
        is KaTypeParameterType -> false
        is KaClassType ->
            typeArguments.all {
                it.type?.let { argument -> argument !is KaStarTypeProjection && argument.isConcrete() }
                    ?: false
            }
        is KaFlexibleType -> lowerBound.isConcrete()
        else -> true
    }

private fun AaAstProvider.returnTypeFor(
    symbol: KaCallableSymbol,
    type: KaType,
    enclosingClass: AstClass,
): AstType {
    require(enclosingClass is AaClass)
    // 型パラメータが絡むときだけ、継承の関係で置き換える（上流の asMemberOf と同じ）
    if (type.isConcrete()) return AaType(this, type)
    return with(session) {
        val declaring = symbol.containingDeclaration as? KaClassSymbol ?: return@with AaType(this@returnTypeFor, type)
        val substitutor = createInheritanceTypeSubstitutor(enclosingClass.symbol, declaring)
        AaType(this@returnTypeFor, substitutor?.substitute(type) ?: type)
    }
}

private fun memberName(symbol: KaCallableSymbol): MemberName {
    val id = symbol.callableId
    val qualifier = id?.classId?.asFqNameString() ?: id?.packageName?.asString().orEmpty()
    return MemberName(qualifier, id?.callableName?.asString().orEmpty())
}

internal class AaFunction(
    override val provider: AaAstProvider,
    val symbol: KaNamedFunctionSymbol,
) : AstFunction(),
    AaAnnotated,
    AaHasModifiers {
    override val declarationSymbol: KaDeclarationSymbol get() = symbol
    override val psi: PsiElement? get() = symbol.psi
    override val annotationList: List<KaAnnotation> get() = symbol.annotations

    val psiFile: KtFile? get() = symbol.psi?.containingFile as? KtFile

    override val parameters: List<AstParam> get() = symbol.valueParameters.map { AaParam(provider, null, it) }

    override val annotations: Sequence<AstAnnotation> get() = symbol.annotations.asSequence().map { AaAnnotation(provider, it) }

    override val name: String get() = symbol.name.asString()

    override val isSuspend: Boolean get() = symbol.isSuspend

    override val packageName: String get() =
        symbol.callableId
            ?.packageName
            ?.asString()
            .orEmpty()

    override val isTopLevel: Boolean get() = symbol.callableId?.classId == null

    override val receiverParameterType: AstType?
        get() = symbol.receiverParameter?.returnType?.let { AaType(provider, it) }

    override fun overrides(other: AstMember): Boolean = other is AaFunction && provider.overrides(symbol, other.symbol)

    override fun signatureEquals(other: AstMember): Boolean = other is AaFunction && provider.signatureEquals(symbol, other.symbol)

    override val returnType: AstType get() = AaType(provider, symbol.returnType)

    override fun returnTypeFor(enclosingClass: AstClass): AstType = provider.returnTypeFor(symbol, symbol.returnType, enclosingClass)

    override fun equals(other: Any?): Boolean = other is AaFunction && symbol == other.symbol

    override fun hashCode(): Int = symbol.hashCode()

    override fun toMemberName(): MemberName = memberName(symbol)
}

private class AaProperty(
    override val provider: AaAstProvider,
    val symbol: KaPropertySymbol,
) : AstProperty(),
    AaAnnotated,
    AaHasModifiers {
    override val declarationSymbol: KaDeclarationSymbol get() = symbol
    override val psi: PsiElement? get() = symbol.psi

    // 上流の KSP 版と同じく、`hasAnnotation` は getter の注釈（`@get:Provides`）を見る
    override val annotationList: List<KaAnnotation> get() = symbol.getter?.annotations.orEmpty()

    override val name: String get() = symbol.name.asString()

    override val receiverParameterType: AstType?
        get() = symbol.receiverParameter?.returnType?.let { AaType(provider, it) }

    override fun overrides(other: AstMember): Boolean = other is AaProperty && provider.overrides(symbol, other.symbol)

    override fun signatureEquals(other: AstMember): Boolean = other is AaProperty && provider.signatureEquals(symbol, other.symbol)

    override val returnType: AstType get() = AaType(provider, symbol.returnType)

    override fun returnTypeFor(enclosingClass: AstClass): AstType = provider.returnTypeFor(symbol, symbol.returnType, enclosingClass)

    override fun annotationsAnnotatedWith(
        packageName: String,
        simpleName: String,
    ): Sequence<AstAnnotation> {
        val fromGetter = provider.annotationsAnnotatedWith(annotationList, packageName, simpleName)
        val fromProperty = provider.annotationsAnnotatedWith(symbol.annotations, packageName, simpleName)
        return (fromGetter + fromProperty).distinct()
    }

    override fun equals(other: Any?): Boolean = other is AaProperty && symbol == other.symbol

    override fun hashCode(): Int = symbol.hashCode()

    override fun toMemberName(): MemberName = memberName(symbol)
}

private class AaParam(
    override val provider: AaAstProvider,
    private val parentClass: AaClass?,
    val symbol: KaValueParameterSymbol,
) : AstParam(),
    AaAnnotated {
    override val psi: PsiElement? get() = symbol.psi
    override val annotationList: List<KaAnnotation> get() = symbol.annotations

    override val name: String get() = symbol.name.asString()

    override val type: AstType get() = AaType(provider, symbol.returnType)

    override val isVal: Boolean
        get() = (symbol.psi as? KtParameter)?.hasValOrVar() ?: (symbol.generatedPrimaryConstructorProperty != null)

    override val isPrivate: Boolean
        get() =
            with(provider.session) {
                parentClass
                    ?.symbol
                    ?.declaredMemberScope
                    ?.callables
                    ?.filterIsInstance<KaPropertySymbol>()
                    ?.firstOrNull { it.name == symbol.name }
                    ?.visibility == KaSymbolVisibility.PRIVATE
            }

    override val hasDefault: Boolean get() = symbol.hasDefaultValue

    override fun toString(): String = "$name: $type"
}

// ---- 型 ----

private class AaBasicElement(
    override val simpleName: String,
) : AstBasicElement()

internal class AaType(
    override val provider: AaAstProvider,
    val type: KaType,
    /** true のとき、型エイリアスを展開した型として扱う（`resolvedType()`）。 */
    private val expandAlias: Boolean = false,
) : AstType(),
    AaAnnotated {
    private val session get() = provider.session
    override val psi: PsiElement? get() = type.annotations.firstOrNull()?.psi

    /** 型エイリアスを使って書かれた型なら、そのエイリアス（AA は型を展開して持ち、書いたエイリアスを別に持つ）。 */
    private val abbreviation get() = if (expandAlias) null else type.abbreviation

    private val classType: KaClassType? get() = type as? KaClassType ?: (type as? KaFlexibleType)?.lowerBound as? KaClassType

    private val classId: ClassId? get() = (abbreviation ?: classType)?.classId

    override val packageName: String
        get() = classId?.packageFqName?.asString().orEmpty()

    override val simpleName: String
        get() =
            classId?.relativeClassName?.asString()
                ?: (type as? KaTypeParameterType)?.name?.asString()
                ?: errorText(type)

    override val arguments: List<AstType>
        get() {
            val projections = (abbreviation ?: classType)?.typeArguments.orEmpty()
            return projections.map {
                check(it !is KaStarTypeProjection) { "Couldn't resolve type for $it from parent type $this" }
                AaType(provider, it.type!!)
            }
        }

    override val isError: Boolean get() = type is KaErrorType

    override fun isUnit(): Boolean = with(session) { type.isUnitType }

    override fun isPlatform(): Boolean = with(session) { type.hasFlexibleNullability }

    override fun isFunction(): Boolean = abbreviation == null && with(session) { type.isFunctionType || type.isSuspendFunctionType }

    override fun isTypeAlias(): Boolean = abbreviation != null

    override fun resolvedType(): AstType = if (abbreviation != null) AaType(provider, type, expandAlias = true) else this

    override fun asElement(): AstBasicElement = AaBasicElement(simpleName)

    override fun toAstClass(): AstClass {
        val symbol = classType?.symbol
        return when (symbol) {
            is KaClassSymbol -> AaClass(provider, symbol)
            is KaTypeAliasSymbol -> ((symbol.expandedType as? KaClassType)?.symbol as? KaClassSymbol)?.let { AaClass(provider, it) }
            else -> null
        } ?: throw IllegalArgumentException("unknown declaration: $type")
    }

    override fun isAssignableFrom(other: AstType): Boolean {
        require(other is AaType)
        return with(session) { other.type.isSubtypeOf(type) }
    }

    /** 型の同一性を決める文字列。名前・null 許容・型引数（上流の eqv と同じ。エイリアスは展開しない）。 */
    fun key(): String =
        buildString {
            fun KaType.append() {
                val abbr = if (this@AaType.expandAlias && this === type) null else abbreviation
                val name =
                    when {
                        abbr != null -> abbr.classId.asFqNameString()
                        this is KaClassType -> classId.asFqNameString()
                        this is KaTypeParameterType -> "<${name.asString()}>"
                        this is KaFlexibleType -> return lowerBound.append()
                        this is KaErrorType -> errorText(this)
                        else -> toString()
                    }
                append(name)
                with(session) {
                    append(
                        if (isMarkedNullable) {
                            "?"
                        } else if (hasFlexibleNullability) {
                            "!"
                        } else {
                            ""
                        },
                    )
                }
                val projections = (abbr ?: this as? KaClassType)?.typeArguments.orEmpty()
                if (projections.isNotEmpty()) {
                    append("<")
                    projections.forEachIndexed { index, projection ->
                        if (index > 0) append(",")
                        when (projection) {
                            is KaStarTypeProjection -> append("*")
                            is KaTypeArgumentWithVariance -> {
                                append(projection.variance.label)
                                projection.type.append()
                            }
                            else -> append("?")
                        }
                    }
                    append(">")
                }
            }
            type.append()
        }

    override fun equals(other: Any?): Boolean = other is AaType && key() == other.key()

    override fun hashCode(): Int = key().hashCode()

    override fun toString(): String =
        (
            if (type is KaErrorType) {
                errorText(type)
            } else {
                try {
                    toTypeName().toString()
                } catch (_: Throwable) {
                    key()
                }
            }
        ).shortenPackage()

    // 型に付いた注釈（`@Named("x") Foo`）。型エイリアスの右辺の注釈も見る
    override val annotationList: List<KaAnnotation>
        get() {
            val own = type.annotations.toList()
            val aliasType = (abbreviation?.symbol as? KaTypeAliasSymbol)?.expandedType
            return own + aliasType?.annotations.orEmpty()
        }

    override fun toTypeName(): TypeName = with(session) { typeNameOf(type, expandAlias) }

    override fun makeNonNullable(): AstType = AaType(provider, with(session) { type.withNullability(false) }, expandAlias)
}

/** 解決できなかった型の名前（書いたとおりの名前が取れれば、それ）。 */
private fun errorText(type: KaType): String =
    (type as? org.jetbrains.kotlin.analysis.api.types.KaClassErrorType)
        ?.qualifiers
        ?.joinToString(".") { it.name.asString() }
        ?.takeIf { it.isNotEmpty() }
        ?: "<ERROR TYPE>"

// ---- KotlinPoet の名前 ----

private fun classNameOf(classId: ClassId): ClassName =
    ClassName(classId.packageFqName.asString(), classId.relativeClassName.pathSegments().map { it.asString() })

private fun KaSession.typeNameOf(
    type: KaType,
    expandAlias: Boolean = false,
): TypeName {
    val nullable = type.isMarkedNullable
    val abbreviation = if (expandAlias) null else type.abbreviation
    return when {
        abbreviation != null -> {
            val base = classNameOf(abbreviation.classId)
            val arguments = abbreviation.typeArguments.map { projectionName(it) }
            val name = if (arguments.isEmpty()) base else base.parameterizedBy(arguments)
            name.copy(nullable = nullable, tags = mapOf(TypeAliasTag::class to TypeAliasTag(typeNameOf(type, expandAlias = true))))
        }
        type is KaFunctionType -> {
            val parameters = type.parameterTypes.map { ParameterSpec.unnamed(typeNameOf(it)) }
            LambdaTypeName
                .get(type.receiverType?.let { typeNameOf(it) }, parameters, typeNameOf(type.returnType))
                .copy(nullable = nullable, suspending = type.isSuspend)
        }
        type is KaClassType -> {
            val base = classNameOf(type.classId)
            val arguments = type.typeArguments.map { projectionName(it) }
            (if (arguments.isEmpty()) base else base.parameterizedBy(arguments)).copy(nullable = nullable)
        }
        type is KaTypeParameterType -> TypeVariableName(type.name.asString()).copy(nullable = nullable)
        type is KaFlexibleType -> typeNameOf(type.lowerBound, expandAlias)
        type is KaDefinitelyNotNullType -> typeNameOf(type.original, expandAlias).copy(nullable = false)
        type is KaCapturedType -> projectionName(type.projection)
        type is KaErrorType -> ClassName("", errorText(type))
        else -> ANY.copy(nullable = nullable)
    }
}

private fun KaSession.projectionName(projection: org.jetbrains.kotlin.analysis.api.types.KaTypeProjection): TypeName =
    when (projection) {
        is KaStarTypeProjection -> STAR
        is KaTypeArgumentWithVariance ->
            when (projection.variance) {
                Variance.IN_VARIANCE -> WildcardTypeName.consumerOf(typeNameOf(projection.type))
                Variance.OUT_VARIANCE -> WildcardTypeName.producerOf(typeNameOf(projection.type))
                else -> typeNameOf(projection.type)
            }
        else -> STAR
    }
