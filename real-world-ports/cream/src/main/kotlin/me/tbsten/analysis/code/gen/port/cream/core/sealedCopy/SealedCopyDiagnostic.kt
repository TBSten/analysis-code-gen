/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/sealedCopy/SealedCopyDiagnostic.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.sealedCopy

import me.tbsten.analysis.code.gen.port.cream.ks.ClassKind
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException

internal fun nonCopyableErrorException(
    sealedClass: KSClassDeclaration,
    nonCopyableLeaves: List<SealedCopyLeaf.NonCopyable>,
    funName: String,
): InvalidCreamUsageException {
    val objectLeaves = nonCopyableLeaves.filter { it.declaration.classKind == ClassKind.OBJECT }
    val classLeaves = nonCopyableLeaves.filterNot { it.declaration.classKind == ClassKind.OBJECT }

    val sealedName = sealedClass.underPackageName
    val message =
        buildString {
            append("Cannot generate $funName() for sealed type '$sealedName' because ")
            if (objectLeaves.isNotEmpty() && classLeaves.isEmpty()) {
                append(
                    "it contains object subtype(s): " +
                        objectLeaves.joinToString { it.declaration.underPackageName },
                )
                append(". Objects are singletons and have no .copy() to delegate to.")
            } else if (objectLeaves.isEmpty() && classLeaves.isNotEmpty()) {
                append(
                    "the following subclass(es) have no compatible 'copy(...)' function: " +
                        classLeaves.joinToString { it.declaration.underPackageName },
                )
            } else {
                append(
                    "the following subtype(s) cannot be copied: " +
                        nonCopyableLeaves.joinToString { it.declaration.underPackageName },
                )
            }
        }

    val solution =
        buildString {
            appendLine("Choose one of the following strategies on @SealedCopy:")
            appendLine("  • @SealedCopy(nonCopyableStrategy = RETURN_AS_IS)")
            appendLine("    → emits 'is X -> this' for non-copyable branches")
            appendLine("  • @SealedCopy(nonCopyableStrategy = RETURN_NULL)")
            appendLine("    → widens the return type to '$sealedName?' and emits 'is X -> null'")
            if (classLeaves.isNotEmpty()) {
                appendLine()
                appendLine("For non-data class subtypes you can also:")
                appendLine("  • Make the subtype a 'data class'")
                appendLine("  • Add a 'copy(...)' member function that accepts the abstract properties")
                appendLine("  • Or annotate that copy-shaped function with @SealedCopy.Via")
            }
        }

    return InvalidCreamUsageException(message = message, solution = solution)
}
