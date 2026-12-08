/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/combineFun/CombineExample.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.combineFun

import me.tbsten.analysis.code.gen.port.cream.core.common.KDocAppender
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration

private fun KSClassDeclaration.lowerCamelName(): String = underPackageName.replaceFirstChar { it.lowercase() }

/**
 * `[A] + [B] -> [Target] copy function.` — the auto description line shared by every
 * combine-function KDoc (CombineTo / CombineFrom, class- and object-target).
 */
internal fun KDocAppender.appendCombineAutoDescription(
    sources: List<KSClassDeclaration>,
    target: KSClassDeclaration,
) {
    val sourcesStr = sources.joinToString(" + ") { "[${it.underPackageName}]" }
    appendLine("$sourcesStr -> [${target.underPackageName}] copy function.")
}

/**
 * The body of a combine-function KDoc example:
 *
 * ```
 * val a = A(...)
 * val b = B(...)
 * val target = a.funName(b = B(...), <extraArgs>)
 * ```
 *
 * [extraArgs] are appended inside the call parentheses after the source params — e.g.
 * `listOf("property = value")` for the "Override property values" example. The source
 * params and extra args are comma-joined together, so no dangling comma is produced when
 * either side is empty (e.g. a single source with no extra args -> `funName()`).
 */
internal fun combineExampleBody(
    sources: List<KSClassDeclaration>,
    funName: String,
    extraArgs: List<String> = emptyList(),
): String {
    val primarySource = sources.firstOrNull() ?: return ""
    val otherSourceParams =
        sources.drop(1).map {
            "${it.lowerCamelName()} = ${it.simpleName.asString()}(...)"
        }
    val callArgs = (otherSourceParams + extraArgs).joinToString(", ")
    return buildString {
        sources.forEach { source ->
            appendLine("val ${source.lowerCamelName()} = ${source.simpleName.asString()}(...)")
        }
        append("val target = ${primarySource.lowerCamelName()}.$funName($callArgs)")
    }
}
