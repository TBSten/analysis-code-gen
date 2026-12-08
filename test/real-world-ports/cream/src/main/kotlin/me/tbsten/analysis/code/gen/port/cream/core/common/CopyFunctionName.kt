/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/CopyFunctionName.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.options.ClassDeclarationInfo
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions

internal fun copyFunctionName(
    source: ClassDeclarationInfo,
    target: ClassDeclarationInfo,
    options: CreamOptions,
): CopyFunctionName {
    val prefix = options.copyFunNamePrefix
    val targetName =
        options
            .copyFunNamingStrategy
            .funName(source, target)
            .let(options.escapeDot.escape)
            .let { if (prefix.lastOrNull()?.isLetter() ?: false) it.replaceFirstChar { it.uppercase() } else it }
    return CopyFunctionName(
        prefix = prefix,
        targetName = targetName,
    )
}

internal data class CopyFunctionName(
    val prefix: String,
    val targetName: String,
) {
    override fun toString(): String = "$prefix$targetName"
}
