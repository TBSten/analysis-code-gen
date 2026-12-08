package me.tbsten.analysis.code.gen.port.dagger

import com.intellij.psi.PsiElement
import com.squareup.javapoet.ClassName
import com.squareup.javapoet.TypeName
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotated
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

// 参考: google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/{validation,binding,xprocessing}/
//   （上流は XProcessing（XTypeElement・XMethodElement など）で宣言を読む。ここは AA で読み、Dagger が見る範囲の値（DaggerModel.kt）にする）

private val INJECT = ClassId.fromString("javax/inject/Inject")
private val SCOPE = ClassId.fromString("javax/inject/Scope")
private val MODULE = ClassId.fromString("dagger/Module")
private val PROVIDES = ClassId.fromString("dagger/Provides")
private val BINDS = ClassId.fromString("dagger/Binds")
private val COMPONENT = ClassId.fromString("dagger/Component")
private val COMPONENT_FACTORY = ClassId.fromString("dagger/Component.Factory")
private val BINDS_INSTANCE = ClassId.fromString("dagger/BindsInstance")

/** 読み取った宣言をためる。ラウンドをまたいで持つ（コンポーネントは、必要な束縛がそろってから作る）。 */
internal class Registry {
    val injectClasses = LinkedHashMap<String, InjectClass>()
    val provides = ArrayList<ProvidesMethod>()
    val binds = ArrayList<BindsMethod>()
    val components = ArrayList<ComponentModel>()

    /** すでに Factory を作った束縛の出力名。 */
    val generatedFactories = HashSet<String>()
}

internal class DaggerResolver(
    private val session: KaSession,
    private val log: CodegenLogger,
) {
    /** 宣言が Dagger の対象で、Native 版が扱えるものなら [registry] に足す。扱えないものは error にする。 */
    fun read(
        files: List<KtFile>,
        registry: Registry,
    ) {
        for (file in files) {
            for (psi in file.collectDescendantsOfType<KtClassOrObject>()) {
                if (psi.parent !is KtFile && psi.parent !is KtClassBody) continue
                if (psi.isLocal) continue
                val symbol = with(session) { psi.symbol as? KaNamedClassSymbol } ?: continue
                readClass(file, psi, symbol, registry)
            }
        }
    }

    private fun readClass(
        file: KtFile,
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        registry: Registry,
    ) {
        val classId = symbol.classId ?: return
        val name = classId.toClassName()
        with(session) {
            if (symbol.annotations.contains(COMPONENT)) {
                readComponent(file, psi, symbol, name)?.let(registry.components::add)
            }
            if (symbol.annotations.contains(MODULE)) readModule(file, psi, symbol, name, registry)

            val injectConstructors =
                (listOfNotNull(psi.primaryConstructor) + psi.secondaryConstructors).filter { ctor ->
                    ctor.symbol.annotations.contains(INJECT)
                }
            if (injectConstructors.size > 1) {
                log.error("Types may only contain one injected constructor", psi)
            } else if (injectConstructors.size == 1) {
                val ctor = injectConstructors.single()
                val params = ctor.valueParameters.map { param(it) ?: return }
                val scope = scopeOf(symbol, psi) ?: if (hasScope(symbol)) return else null
                registry.injectClasses[name.toString()] = InjectClass(name, params, scope, file, psi)
            }
        }
    }

    private fun KaSession.readModule(
        file: KtFile,
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        name: ClassName,
        registry: Registry,
    ) {
        for (function in psi.body
            ?.declarations
            .orEmpty()
            .filterIsInstance<KtNamedFunction>()) {
            val fn = function.symbol
            if (fn.annotations.contains(BINDS)) {
                if (function.valueParameters.size != 1) {
                    log.error("@Binds methods must have exactly one parameter", function)
                    continue
                }
                if (hasScope(fn)) {
                    unsupported("スコープ付きの @Binds", function)
                    continue
                }
                val impl = param(function.valueParameters.single()) ?: continue
                val returns = javaType(fn.returnType, function) ?: continue
                registry.binds += BindsMethod(name, function.name!!, impl, returns, file)
                continue
            }
            if (!fn.annotations.contains(PROVIDES)) continue
            if (symbol.classKind != KaClassKind.OBJECT) {
                unsupported("@Module がオブジェクトでないクラス（インスタンスのモジュール）", function)
                continue
            }
            val params = function.valueParameters.map { param(it) ?: return@readModule }
            val returns = javaType(fn.returnType, function) ?: continue
            val scope = scopeOf(fn, function) ?: if (hasScope(fn)) continue else null
            registry.provides +=
                ProvidesMethod(name, true, function.name!!, params, returns, scope, file)
        }
        for (member in psi.body?.declarations.orEmpty()) {
            if (member is KtProperty && with(this) { member.symbol.annotations.contains(PROVIDES) }) {
                unsupported("プロパティの @Provides", member)
            }
        }
    }

    private fun KaSession.readComponent(
        file: KtFile,
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
        name: ClassName,
    ): ComponentModel? {
        val annotation = symbol.annotations[COMPONENT].first()
        val args = annotation.arguments.associate { it.name.asString() to it.expression }
        for (unsupportedArg in listOf("dependencies")) {
            val value = args[unsupportedArg] as? KaAnnotationValue.ArrayValue
            if (value != null && value.values.isNotEmpty()) {
                unsupported("@Component($unsupportedArg = …)", psi)
                return null
            }
        }
        val modules =
            (args["modules"] as? KaAnnotationValue.ArrayValue)?.values.orEmpty().map { value ->
                val id = (value as? KaAnnotationValue.ClassLiteralValue)?.classId
                if (id == null) {
                    unsupported("解決できない @Component(modules = …)", psi)
                    return null
                }
                id.toClassName()
            }
        val scope = scopeOf(symbol, psi) ?: if (hasScope(symbol)) return null else null

        val entryPoints = ArrayList<EntryPoint>()
        var creator: Creator? = null
        for (member in psi.body?.declarations.orEmpty()) {
            when (member) {
                is KtProperty -> {
                    val type = javaType(member.symbol.returnType, member) ?: return null
                    entryPoints += EntryPoint(getterName(member.name!!, type), type)
                }
                is KtNamedFunction -> {
                    if (member.valueParameters.isNotEmpty() || member.typeParameters.isNotEmpty()) {
                        unsupported("引数を持つコンポーネントのメソッド（メンバーインジェクション・サブコンポーネント）", member)
                        return null
                    }
                    val type = javaType(member.symbol.returnType, member) ?: return null
                    entryPoints += EntryPoint(member.name!!, type)
                }
                is KtClassOrObject -> {
                    val nested = member.symbol as? KaNamedClassSymbol ?: continue
                    if (nested.annotations.contains(COMPONENT_FACTORY)) {
                        creator = readCreator(member, nested) ?: return null
                    } else if (nested.annotations.any { it.classId?.asSingleFqName()?.asString() == "dagger.Component.Builder" }) {
                        unsupported("@Component.Builder", member)
                        return null
                    }
                }
            }
        }
        return ComponentModel(name, scope, modules, entryPoints, creator, file, psi)
    }

    private fun KaSession.readCreator(
        psi: KtClassOrObject,
        symbol: KaNamedClassSymbol,
    ): Creator? {
        val functions =
            psi.body
                ?.declarations
                .orEmpty()
                .filterIsInstance<KtNamedFunction>()
                .filter { it.bodyExpression == null }
        val create = functions.singleOrNull()
        if (create == null) {
            log.error("@Component.Factory types must have exactly one abstract method", psi)
            return null
        }
        val params =
            create.valueParameters.map { parameter ->
                if (!parameter.symbol.annotations.contains(BINDS_INSTANCE)) {
                    unsupported("@BindsInstance の付いていない @Component.Factory のパラメータ（モジュール・コンポーネントの依存）", parameter)
                    return null
                }
                param(parameter) ?: return null
            }
        return Creator(symbol.classId!!.toClassName(), create.name!!, params)
    }

    private fun KaSession.param(parameter: KtParameter): Param? {
        val type = javaType(parameter.symbol.returnType, parameter) ?: return null
        return Param(parameter.name!!, type)
    }

    /** 付けられた注釈のうち、`@Scope` が付いた注釈（`@Singleton` など）。 */
    private fun KaSession.scopeOf(
        owner: KaAnnotated,
        psi: PsiElement,
    ): ClassName? {
        val scopes = owner.annotations.filter { isScopeAnnotation(it.classId) }.mapNotNull { it.classId }
        if (scopes.size > 1) {
            log.error("More than one scope annotation: ${scopes.joinToString()}", psi)
            return null
        }
        return scopes.singleOrNull()?.toClassName()
    }

    private fun KaSession.hasScope(owner: KaAnnotated): Boolean = owner.annotations.any { isScopeAnnotation(it.classId) }

    private fun KaSession.isScopeAnnotation(classId: ClassId?): Boolean {
        if (classId == null) return false
        return findClass(classId)?.annotations?.contains(SCOPE) == true
    }

    private fun KaSession.javaType(
        type: KaType,
        psi: PsiElement,
    ): TypeName? {
        if (type !is KaClassType) {
            unsupported("型 $type", psi)
            return null
        }
        if (type.isMarkedNullable) {
            unsupported("null 許容の型", psi)
            return null
        }
        if (type.typeArguments.isNotEmpty()) {
            unsupported("型引数を持つ型（Provider・Lazy・ジェネリクスの束縛）", psi)
            return null
        }
        return when (val id = type.classId.asSingleFqName().asString()) {
            "kotlin.Long" -> TypeName.LONG
            "kotlin.Int" -> TypeName.INT
            "kotlin.Boolean" -> TypeName.BOOLEAN
            "kotlin.Byte" -> TypeName.BYTE
            "kotlin.Short" -> TypeName.SHORT
            "kotlin.Char" -> TypeName.CHAR
            "kotlin.Float" -> TypeName.FLOAT
            "kotlin.Double" -> TypeName.DOUBLE
            "kotlin.String" -> ClassName.get("java.lang", "String")
            "kotlin.Any" -> ClassName.OBJECT
            else -> {
                if (id.startsWith("kotlin.")) {
                    unsupported("型 $id", psi)
                    null
                } else {
                    type.classId.toClassName()
                }
            }
        }
    }

    private fun unsupported(
        what: String,
        psi: PsiElement,
    ) {
        log.error("[Native] Dagger の Native 版が扱えない宣言: $what（ADR-164）", psi)
    }

    private fun getterName(
        property: String,
        type: TypeName,
    ): String =
        if (type == TypeName.BOOLEAN && property.startsWith("is") && property.getOrNull(2)?.isUpperCase() == true) {
            property
        } else {
            "get" + property.replaceFirstChar { it.uppercase() }
        }
}

internal fun ClassId.toClassName(): ClassName {
    val names = relativeClassName.pathSegments().map { it.asString() }
    return ClassName.get(packageFqName.asString(), names.first(), *names.drop(1).toTypedArray())
}
