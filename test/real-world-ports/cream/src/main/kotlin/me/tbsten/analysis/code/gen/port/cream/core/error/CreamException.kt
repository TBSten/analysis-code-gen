/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/error/CreamException.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.error

import me.tbsten.analysis.code.gen.port.cream.util.appendLines

internal abstract class CreamException(
    message: String,
    solution: String? = null,
    cause: Throwable? = null,
) : Exception(
        buildString {
            appendLine(message)

            if (solution != null) {
                appendLine()
                appendLine("Solution: ")
                solution.lineSequence().forEach {
                    appendLine("  $it")
                }
            }
        },
        cause,
    )

internal open class InvalidCreamUsageException(
    message: String,
    solution: String?,
    cause: Throwable? = null,
) : CreamException(
        message = "Invalid cream usage: $message",
        solution = solution,
        cause = cause,
    )

internal class InvalidCreamOptionException(
    message: String,
    solution: String?,
    cause: Throwable? = null,
) : InvalidCreamUsageException(
        message = "Invalid option: $message",
        solution = solution,
        cause = cause,
    )

internal class UnknownCreamException(
    message: String? = null,
    solution: String? = null,
    cause: Throwable? = null,
) : CreamException(
        // `+ null` would render as the literal "null", so the suffix defaults to "" instead.
        message = "Unexpected error" + (message?.let { ": $it" } ?: ""),
        solution = solution ?: reportToGithub(),
        cause = cause,
    )

internal fun reportToGithub(vararg with: String): String =
    buildString {
        appendLines(
            "Please report this issue at:",
            "",
            "    https://github.com/TBSten/cream/issues",
            "",
        )

        if (with.isNotEmpty()) {
            appendLines("  and report problems with:")

            with.forEach {
                appendLines("    - $it")
            }

            appendLine()
        }
    }
