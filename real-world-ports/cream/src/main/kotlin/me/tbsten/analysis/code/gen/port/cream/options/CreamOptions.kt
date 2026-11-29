/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/options/CreamOptions.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.options

import me.tbsten.analysis.code.gen.port.cream.runtime.CopyVisibility
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamOptionException
import me.tbsten.analysis.code.gen.port.cream.util.lines
import kotlin.reflect.KProperty1

internal data class CreamOptions(
    val copyFunNamePrefix: String,
    val copyFunNamingStrategy: CopyFunNamingStrategy,
    val escapeDot: EscapeDot,
    val notCopyToObject: Boolean,
    val defaultVisibility: CopyVisibility,
    val autoValueClassMapping: Boolean,
) {
    companion object {
        val default: CreamOptions =
            CreamOptions(
                copyFunNamePrefix = "copyTo",
                copyFunNamingStrategy = CopyFunNamingStrategy.default,
                escapeDot = EscapeDot.default,
                notCopyToObject = false,
                defaultVisibility = CopyVisibility.INHERIT,
                autoValueClassMapping = false,
            )

        val properties: List<KProperty1<CreamOptions, *>> =
            listOf(
                CreamOptions::copyFunNamePrefix,
                CreamOptions::copyFunNamingStrategy,
                CreamOptions::escapeDot,
                CreamOptions::notCopyToObject,
                CreamOptions::defaultVisibility,
                CreamOptions::autoValueClassMapping,
            )
    }
}

internal fun Map<String, String>.toCreamOptions(): CreamOptions =
    CreamOptions(
        copyFunNamePrefix =
            this["cream.copyFunNamePrefix"] ?: CreamOptions.default.copyFunNamePrefix,
        copyFunNamingStrategy =
            try {
                CopyFunNamingStrategy.valueOf(
                    this["cream.copyFunNamingStrategy"] ?: CreamOptions.default.copyFunNamingStrategy.name,
                )
            } catch (e: IllegalArgumentException) {
                invalidCopyFunNamingStrategyError(
                    actualValue = this["cream.copyFunNamingStrategy"],
                    cause = e,
                )
            },
        escapeDot =
            try {
                EscapeDot.valueOf(
                    this["cream.escapeDot"] ?: CreamOptions.default.escapeDot.name,
                )
            } catch (e: IllegalArgumentException) {
                invalidEscapeDotError(
                    actualValue = this["cream.escapeDot"],
                    cause = e,
                )
            },
        notCopyToObject =
            this["cream.notCopyToObject"]?.lowercase() == "true",
        defaultVisibility =
            this["cream.defaultVisibility"]?.let { rawValue ->
                try {
                    // Accept the CopyVisibility enum names case-insensitively, so both
                    // "INTERNAL" (the serialized form) and "internal" are valid.
                    CopyVisibility.valueOf(rawValue.uppercase())
                } catch (e: IllegalArgumentException) {
                    invalidDefaultVisibilityError(
                        actualValue = rawValue,
                        cause = e,
                    )
                }
            } ?: CreamOptions.default.defaultVisibility,
        // Default false (issue #21): the automatic value class mapping is opt-in, so only an
        // explicit "true" enables it, mirroring notCopyToObject's lenient boolean parsing (no
        // invalid-value error).
        autoValueClassMapping =
            this["cream.autoValueClassMapping"]?.lowercase() == "true",
    )

@Suppress("NOTHING_TO_INLINE")
private inline fun invalidCopyFunNamingStrategyError(
    actualValue: String?,
    cause: IllegalArgumentException,
): Nothing =
    throw InvalidCreamOptionException(
        message =
            lines(
                "Invalid ksp.arg[\"cream.copyFunNamingStrategy\"] = $actualValue.",
                "It must be on of ${CopyFunNamingStrategy.entries.joinToString(", ")}",
            ),
        solution =
            lines(
                "Set one of the following for ksp.arg: \n",
                "",
                *CopyFunNamingStrategy.entries
                    .map { "  - \"${it.name}\"" }
                    .toTypedArray(),
                "",
            ),
        cause = cause,
    )

@Suppress("NOTHING_TO_INLINE")
private inline fun invalidEscapeDotError(
    actualValue: String?,
    cause: IllegalArgumentException,
): Nothing =
    throw InvalidCreamOptionException(
        message = "Invalid ksp.arg[\"cream.escapeDot\"] = $actualValue",
        solution =
            lines(
                "Set one of the following for ksp.arg:",
                "",
                *EscapeDot.entries
                    .map { "  - $it" }
                    .toTypedArray(),
                "",
            ),
        cause = cause,
    )

@Suppress("NOTHING_TO_INLINE")
private inline fun invalidDefaultVisibilityError(
    actualValue: String?,
    cause: IllegalArgumentException,
): Nothing =
    throw InvalidCreamOptionException(
        message =
            lines(
                "Invalid ksp.arg[\"cream.defaultVisibility\"] = $actualValue.",
                "It must be one of ${CopyVisibility.entries.joinToString(", ") { it.name }}",
            ),
        solution =
            lines(
                "Set one of the following for ksp.arg:",
                "",
                *CopyVisibility.entries
                    .map { "  - \"${it.name}\"" }
                    .toTypedArray(),
                "",
            ),
        cause = cause,
    )
