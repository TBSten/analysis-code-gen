/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/childOptionals/ChildOptionalsDiagnostics.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。
package me.tbsten.analysis.code.gen.port.cream.feature.childOptionals

import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSPropertyDeclaration
import me.tbsten.analysis.code.gen.port.cream.runtime.ChildOptionals
import me.tbsten.analysis.code.gen.port.cream.core.common.reportCreamError
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException

private val annotationName = ChildOptionals.simpleName

/**
 * The blanket sweep found a property whose type references type parameter(s) the annotated
 * parent does not pin. A warning (not an error): the user did not single this property out, and
 * the rest of the hierarchy generates fine — but silence would make the missing accessor look
 * like a bug.
 */
internal fun KSPLogger.warnChildOptionalsUnpinnedTypeParameters(
    property: KSPropertyDeclaration,
    unpinnedNames: List<String>,
    parent: KSClassDeclaration,
) {
    val displayName = property.qualifiedName?.asString() ?: property.simpleName.asString()
    val parentName = parent.qualifiedName?.asString() ?: parent.simpleName.asString()
    warn(
        "@$annotationName skipped property $displayName: its type references type parameter(s) " +
            "${unpinnedNames.joinToString(", ")} not pinned by the sealed parent $parentName, so no accessor " +
            "can be generated for it. Pin the type parameter on $parentName (e.g. `Child<T> : Parent<T>`) " +
            "to include it.",
        property,
    )
}

/**
 * An `@ChildOptionals.Exclude` that removed nothing: the property is not swept into any generated
 * accessor (its class is outside a `@ChildOptionals` hierarchy, or it was already skipped for
 * another reason). A warning, not an error — the exclude is redundant but harmless. Mirrors the
 * `@CopyToChildren.Exclude` / `@CopyFrom.Exclude` no-effect warnings.
 */
internal fun KSPLogger.warnChildOptionalsExcludeHasNoEffect(property: KSPropertyDeclaration) {
    val displayName = property.qualifiedName?.asString() ?: property.simpleName.asString()
    warn(
        "@Exclude on '$displayName' has no effect: it is not swept into a @$annotationName-generated accessor.",
        property,
    )
}

internal fun KSPLogger.reportChildOptionalsNotADeclaration(annotated: KSAnnotated) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "@$annotationName must be applied to a sealed class/interface.",
            solution = "Please apply @$annotationName to a `sealed class` or `sealed interface`.",
        ),
        annotated,
    )
}

internal fun KSPLogger.reportChildOptionalsNotSealed(annotated: KSClassDeclaration) {
    // Avoid `fullName`, which throws UnknownCreamException when qualifiedName is null
    // (e.g. local/anonymous declarations) and would mask this InvalidCreamUsageException.
    val displayName = annotated.qualifiedName?.asString() ?: annotated.simpleName.asString()
    reportCreamError(
        InvalidCreamUsageException(
            message =
                "@$annotationName must be applied to a sealed class/interface, " +
                    "but $displayName is not sealed (classKind: ${annotated.classKind}).",
            solution = "Make $displayName a `sealed class` or `sealed interface`.",
        ),
        annotated,
    )
}
