package me.tbsten.analysis.code.gen.port.cream.ks

import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolLocation
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility

// KSP の `utils.kt`（getVisibility・getConstructors など）と同じ名前・同じ意味の拡張関数（ADR-105）。

internal fun KSClassDeclaration.getDeclaredFunctions(): Sequence<KSFunctionDeclaration> =
    declarations.filterIsInstance<KSFunctionDeclaration>()

internal fun KSClassDeclaration.getDeclaredProperties(): Sequence<KSPropertyDeclaration> =
    declarations.filterIsInstance<KSPropertyDeclaration>()

internal fun KSClassDeclaration.getConstructors(): Sequence<KSFunctionDeclaration> = getDeclaredFunctions().filter { it.isConstructor }

internal fun KSClassDeclaration.isAbstract(): Boolean = classKind == ClassKind.INTERFACE || modifiers.contains(Modifier.ABSTRACT)

/** インターフェースのプロパティは、getter / setter に本体が無ければ abstract（KSP の `isAbstract` と同じ）。 */
internal fun KSPropertyDeclaration.isAbstract(): Boolean {
    if (modifiers.contains(Modifier.ABSTRACT)) return true
    val parentClass = parentDeclaration as? KSClassDeclaration ?: return false
    if (parentClass.classKind != ClassKind.INTERFACE) return false
    return (this as KsProperty).hasNoAccessorBody()
}

/** KSP の `getVisibility`。ソースの宣言は明示された修飾子だけを見る。 */
internal fun KSDeclaration.getVisibility(): Visibility {
    val declaration = this as? KsDeclarationBase
    return when {
        modifiers.contains(Modifier.PUBLIC) -> Visibility.PUBLIC
        modifiers.contains(Modifier.OVERRIDE) -> declaration?.symbolVisibility() ?: Visibility.PUBLIC
        declaration?.isLocalDeclaration() == true -> Visibility.LOCAL
        modifiers.contains(Modifier.PRIVATE) -> Visibility.PRIVATE
        modifiers.contains(Modifier.PROTECTED) -> Visibility.PROTECTED
        modifiers.contains(Modifier.INTERNAL) -> Visibility.INTERNAL
        else -> Visibility.PUBLIC
    }
}

internal fun KsDeclarationBase.symbolVisibility(): Visibility =
    when (declarationSymbol.visibility) {
        KaSymbolVisibility.PUBLIC -> Visibility.PUBLIC
        KaSymbolVisibility.PRIVATE -> Visibility.PRIVATE
        KaSymbolVisibility.INTERNAL -> Visibility.INTERNAL
        KaSymbolVisibility.PROTECTED, KaSymbolVisibility.PACKAGE_PROTECTED -> Visibility.PROTECTED
        else -> Visibility.PUBLIC
    }

internal fun KsDeclarationBase.isLocalDeclaration(): Boolean = declarationSymbol.location == KaSymbolLocation.LOCAL

/** KSP の `getAllSuperTypes`（直接の上位型 → さらにその上位、重複なし）。 */
internal fun KSClassDeclaration.getAllSuperTypes(): Sequence<KSType> {
    fun KSTypeAlias.actual(): KSClassDeclaration? =
        when (val declaration = type.resolve().declaration) {
            is KSClassDeclaration -> declaration
            is KSTypeAlias -> declaration.actual()
            else -> null
        }

    fun KSTypeParameter.upperBounds(): Sequence<KSClassDeclaration> =
        bounds.flatMap {
            when (val declaration = it.resolve().declaration) {
                is KSClassDeclaration -> sequenceOf(declaration)
                is KSTypeAlias -> listOfNotNull(declaration.actual()).asSequence()
                is KSTypeParameter -> declaration.upperBounds()
                else -> emptySequence()
            }
        }
    return superTypes
        .map { it.resolve() }
        .plus(
            superTypes
                .map { it.resolve().declaration }
                .flatMap {
                    when (it) {
                        is KSClassDeclaration -> it.getAllSuperTypes()
                        is KSTypeAlias -> it.actual()?.getAllSuperTypes().orEmpty()
                        is KSTypeParameter -> it.upperBounds().flatMap { bound -> bound.getAllSuperTypes() }
                        else -> emptySequence()
                    }
                },
        ).distinct()
}

// ---- アノテーション（getAnnotationsByType の代わり。KSP のプロキシは使わず、必要な値だけを読む） ----

/** `@CopyTo.Map` などの `vararg propertyNames`。 */
internal class MapAnnotationView(
    val propertyNames: Array<String>,
)

internal fun KSAnnotated.getAnnotationsByType(annotation: CreamAnnotation): Sequence<MapAnnotationView> =
    annotations
        .filter {
            it.annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == annotation.qualifiedName
        }.map { found ->
            val names =
                found.arguments
                    .firstOrNull { it.name?.asString() == "propertyNames" }
                    ?.value
                    .let { it as? List<*> }
                    ?.filterIsInstance<String>()
                    .orEmpty()
            MapAnnotationView(names.toTypedArray())
        }

/** `@Deprecated` の message と level。 */
internal class DeprecatedView(
    val message: String,
    val level: DeprecationLevel,
)

internal fun KSAnnotated.deprecatedView(): DeprecatedView? =
    annotations
        .firstOrNull {
            it.annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == "kotlin.Deprecated"
        }?.let { found ->
            val message = found.arguments.firstOrNull { it.name?.asString() == "message" }?.value as? String ?: ""
            val levelName =
                when (val level = found.arguments.firstOrNull { it.name?.asString() == "level" }?.value) {
                    is KSEnumEntryValue -> level.simpleName
                    else -> null
                }
            DeprecatedView(message, levelName?.let { runCatching { DeprecationLevel.valueOf(it) }.getOrNull() } ?: DeprecationLevel.WARNING)
        }

internal fun KSAnnotation.fullName(): String? =
    annotationType
        .resolve()
        .declaration.qualifiedName
        ?.asString()

@Suppress("unused")
private val unusedKinds = listOf(KaClassKind.CLASS, KaSymbolModality.FINAL)
