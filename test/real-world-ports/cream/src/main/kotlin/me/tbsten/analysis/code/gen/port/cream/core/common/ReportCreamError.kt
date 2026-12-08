/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/ReportCreamError.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSNode
import me.tbsten.analysis.code.gen.port.cream.core.error.CreamException
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException

/**
 * Report a user-misuse [CreamException] (invalid annotation usage / invalid option) as a clean,
 * positioned `COMPILATION_ERROR` via [KSPLogger.error], rather than letting it propagate as a raw
 * `throw` (which KSP reports as an `INTERNAL_ERROR` — a "processor crashed" stack trace plus, in
 * the worst case, a half-written generated file).
 *
 * [ksNode] anchors the diagnostic to the offending declaration / annotation so the file and line
 * are shown and IDE navigation works. Pass `null` only for errors that have no source location
 * (e.g. an invalid KSP option, which comes from the build script, not the user's source).
 *
 * Mirrors the `reportRejection` helper used by the target-kind dispatcher
 * ([me.tbsten.analysis.code.gen.port.cream.core.copyFun.appendCopyFunction]); both funnel cream's user-facing errors
 * through `logger.error` so every misuse surfaces the same way. After calling this, the caller
 * MUST stop processing the offending unit (e.g. `return@forEach`) so no partial file is emitted.
 */
internal fun KSPLogger.reportCreamError(
    exception: CreamException,
    ksNode: KSNode?,
) {
    // CreamException always builds a non-null message; orEmpty() keeps the call non-null without
    // an unsafe assertion.
    error(exception.message.orEmpty(), ksNode)
}

/**
 * Casts this [KSAnnotated] to [KSDeclaration], reporting a clean error and returning `null` when
 * the cast fails. Callers must stop processing the unit on `null` (e.g. `?: return@forEach`).
 *
 * Use when an annotation requires a declaration target (class / interface / typealias) and may be
 * incorrectly applied to a non-declaration (e.g. a function parameter).
 */
context(logger: KSPLogger)
internal fun KSAnnotated.asDeclarationOrReport(annotationSimpleName: String): KSDeclaration? =
    this as? KSDeclaration
        ?: run {
            logger.reportCreamError(
                InvalidCreamUsageException(
                    message = "@$annotationSimpleName must be applied to a class, interface, or typealias.",
                    solution = "Please apply @$annotationSimpleName to `class`, `interface`, or `typealias`",
                ),
                this,
            )
            null
        }

/**
 * Casts this [KSAnnotated] to [KSClassDeclaration], reporting a clean error and returning `null` when
 * the cast fails. Callers must stop processing the unit on `null` (e.g. `?: return@forEach`).
 *
 * Use for annotations that require a `class` / `object` target (e.g. `@CopyMapping` /
 * `@CombineMapping`), which may be incorrectly applied to a non-class declaration.
 */
context(logger: KSPLogger)
internal fun KSAnnotated.asClassDeclarationOrReport(annotationSimpleName: String): KSClassDeclaration? =
    this as? KSClassDeclaration
        ?: run {
            logger.reportCreamError(
                InvalidCreamUsageException(
                    message = "@$annotationSimpleName must be applied to a class.",
                    solution = "Please apply @$annotationSimpleName to a `class` or `object`",
                ),
                this,
            )
            null
        }
