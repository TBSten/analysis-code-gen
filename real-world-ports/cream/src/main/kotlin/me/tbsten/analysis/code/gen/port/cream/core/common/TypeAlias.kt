/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/TypeAlias.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSNode
import me.tbsten.analysis.code.gen.port.cream.ks.KSTypeAlias
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException

/**
 * Resolves a type alias to its underlying class declaration.
 *
 * If the declaration is already a KSClassDeclaration, returns it directly.
 * If it's a KSTypeAlias, recursively resolves it to the underlying class.
 *
 * @return The underlying KSClassDeclaration, or null if resolution fails
 */
internal fun KSDeclaration.resolveToClassDeclaration(): KSClassDeclaration? =
    when (this) {
        is KSClassDeclaration -> this
        is KSTypeAlias -> {
            // Resolve the type alias to its underlying type
            val underlyingType = this.type.resolve()
            val underlyingDeclaration = underlyingType.declaration

            // Recursively resolve in case of nested type aliases
            underlyingDeclaration.resolveToClassDeclaration()
        }
        else -> null
    }

/**
 * Build the [InvalidCreamUsageException] describing why this declaration could not be resolved to a
 * class. Single source of truth for the message used by [resolveClassDeclarationOrReport].
 */
private fun KSDeclaration.unresolvableClassException(
    annotationName: String,
    context: String,
): InvalidCreamUsageException =
    InvalidCreamUsageException(
        message =
            if (context.isEmpty()) {
                "$fullName must be class, interface, or typealias."
            } else {
                "$fullName ($context) must be class, interface, or typealias."
            },
        solution =
            if (context.isEmpty()) {
                "Please apply @$annotationName to `class`, `interface`, or `typealias`"
            } else {
                "Specify class, interface, or typealias in $context."
            },
    )

/**
 * Resolves a declaration to a class declaration, emitting a clean positioned `COMPILATION_ERROR`
 * via [KSPLogger.error] (anchored at [ksNode], defaulting to this declaration) and returning `null`
 * instead of throwing when resolution fails, so the caller can skip the offending unit without
 * crashing KSP with an `INTERNAL_ERROR`.
 *
 * @param annotationName The name of the annotation being processed (e.g., "CopyTo", "CopyFrom")
 * @param context Additional context for the error message (e.g., "Specified in @CopyTo.targets of Foo")
 */
internal fun KSDeclaration.resolveClassDeclarationOrReport(
    annotationName: String,
    logger: KSPLogger,
    context: String = "",
    ksNode: KSNode = this,
): KSClassDeclaration? {
    val resolved = this.resolveToClassDeclaration()
    if (resolved == null) {
        logger.error(unresolvableClassException(annotationName, context).message.orEmpty(), ksNode)
    }
    return resolved
}
