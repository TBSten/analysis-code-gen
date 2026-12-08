/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/sealedCopy/SealedCopyLeaf.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。
package me.tbsten.analysis.code.gen.port.cream.core.sealedCopy

import me.tbsten.analysis.code.gen.port.cream.ks.isAbstract
import me.tbsten.analysis.code.gen.port.cream.ks.ClassKind
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSFunctionDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSPropertyDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSValueParameter
import me.tbsten.analysis.code.gen.port.cream.ks.Modifier
import me.tbsten.analysis.code.gen.port.cream.runtime.SealedCopy
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument

/**
 * A concrete leaf of a `@SealedCopy` hierarchy, classified purely by whether it is **copyable** —
 * whether there is a `copy`-shaped function we can delegate to. See [classify].
 */
internal sealed interface SealedCopyLeaf {
    val declaration: KSClassDeclaration

    data class Copyable(
        override val declaration: KSClassDeclaration,
        val funName: String,
        /**
         * Arguments to pass at the delegate call site, one per delegate parameter that is supplied by an
         * abstract property. Each binding renders as `parameterName = abstractPropertyName` — the left side is
         * the delegate's own parameter name, the right side is the generated `copy()` parameter (which is named
         * after the abstract property). For the default `copy` path this is the identity over the abstract
         * properties (`x = x`); for a [SealedCopy.Via] delegate it reflects the delegate's parameter names and
         * any [SealedCopy.Map] renames, and omits defaulted parameters that do not map to an abstract property.
         */
        val argumentBindings: List<ArgumentBinding>,
    ) : SealedCopyLeaf

    data class NonCopyable(
        override val declaration: KSClassDeclaration,
    ) : SealedCopyLeaf
}

/** One argument of a delegate call: `parameterName = abstractPropertyName`. */
internal data class ArgumentBinding(
    val parameterName: String,
    val abstractPropertyName: String,
)

internal fun KSClassDeclaration.collectAbstractProperties(): List<KSPropertyDeclaration> =
    getAllProperties()
        .filter { it.isAbstract() }
        .toList()

/** Functions on this subtype marked with [SealedCopy.Via] (the explicit delegate marker). */
internal fun KSClassDeclaration.viaFunctions(): Sequence<KSFunctionDeclaration> =
    getAllFunctions()
        .filter { it.annotationsOf(SealedCopy.Via).any() }

/** The abstract property this parameter binds to: its [SealedCopy.Map] `value`, or the parameter name. */
internal fun KSValueParameter.mappedAbstractPropertyName(): String? {
    val paramName = name?.asString() ?: return null
    return annotationsOf(SealedCopy.Map)
        .firstOrNull()
        ?.getArgument<String>("value")
        ?: paramName
}

/**
 * A leaf is classified purely by whether it is **copyable** — whether there is a
 * `copy`-shaped function we can delegate to. The subtype's *kind* (object / data class /
 * plain class) is not a category in its own right; it only feeds the single
 * copyable-or-not question answered by [hasDelegatableCopy].
 *
 * A subtype can also point cream at an explicit delegate by annotating that function with
 * [SealedCopy.Via]; when present, the annotated function's own name is used and each of its
 * parameters is bound to an abstract property (by name or via [SealedCopy.Map]). The delegate
 * is validated separately (see [collectSealedCopyViaErrors]); [classify] trusts that validation ran and
 * simply builds the argument bindings from the first `@Via` function.
 */
internal fun KSClassDeclaration.classify(abstractProperties: List<KSPropertyDeclaration>): SealedCopyLeaf {
    val viaFunction = viaFunctions().firstOrNull()
    return when {
        viaFunction != null ->
            SealedCopyLeaf.Copyable(
                declaration = this,
                funName = viaFunction.simpleName.asString(),
                argumentBindings = viaFunction.toArgumentBindings(abstractProperties),
            )

        hasDelegatableCopy(abstractProperties) ->
            SealedCopyLeaf.Copyable(
                declaration = this,
                funName = "copy",
                argumentBindings = abstractProperties.identityBindings(),
            )

        else -> SealedCopyLeaf.NonCopyable(this)
    }
}

/**
 * Build the delegate call arguments for a [SealedCopy.Via] function: for each parameter that resolves to an
 * abstract property (by name, or by [SealedCopy.Map]'s `value`), emit `parameterName = abstractPropertyName`.
 * Parameters that do not map to an abstract property are omitted — validation guarantees such parameters have
 * a default value, so the call still compiles.
 */
private fun KSFunctionDeclaration.toArgumentBindings(abstractProperties: List<KSPropertyDeclaration>): List<ArgumentBinding> {
    val abstractNames = abstractProperties.map { it.simpleName.asString() }.toSet()
    return parameters.mapNotNull { param ->
        val paramName = param.name?.asString() ?: return@mapNotNull null
        val abstractName = param.mappedAbstractPropertyName() ?: return@mapNotNull null
        if (abstractName in abstractNames) ArgumentBinding(paramName, abstractName) else null
    }
}

/** The default `copy` delegate accepts every abstract property under its own name: `x = x`. */
private fun List<KSPropertyDeclaration>.identityBindings(): List<ArgumentBinding> =
    map { prop ->
        val name = prop.simpleName.asString()
        ArgumentBinding(parameterName = name, abstractPropertyName = name)
    }

/**
 * Whether this leaf exposes a default `copy(...)` to delegate to (consulted only when the
 * subtype does not mark an explicit delegate with [SealedCopy.Via]):
 *  - an `object` is a singleton with nothing to copy → never copyable
 *  - a `data class` has a synthetic `copy(...)` that KSP does not surface, so we trust it;
 *    the Kotlin compiler still rejects the generated source if that synthetic shape
 *    diverges from the abstract properties, giving a clear use-site diagnostic
 *  - otherwise a `copy(...)` must actually be declared and accept every abstract property
 */
private fun KSClassDeclaration.hasDelegatableCopy(abstractProperties: List<KSPropertyDeclaration>): Boolean {
    if (classKind == ClassKind.OBJECT) return false
    if (modifiers.contains(Modifier.DATA) && classKind == ClassKind.CLASS) return true
    return findCompatibleCopyFunction("copy", abstractProperties) != null
}

private fun KSClassDeclaration.findCompatibleCopyFunction(
    funName: String,
    abstractProperties: List<KSPropertyDeclaration>,
): KSFunctionDeclaration? =
    getAllFunctions()
        .firstOrNull { func ->
            if (func.simpleName.asString() != funName) return@firstOrNull false
            abstractProperties.all { absProp ->
                val propName = absProp.simpleName.asString()
                val propType = absProp.type.resolve()
                func.parameters.any { param ->
                    param.name?.asString() == propName &&
                        isParameterAssignableFromProperty(propType, param.type.resolve())
                }
            }
        }
