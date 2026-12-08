/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/CodeGeneratorExt.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.CodeGenerator
import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSName

/**
 * Write a generated Kotlin file, but only when [block] actually produces declarations.
 *
 * [block] is run first against an in-memory buffer and must write **only declarations** — the
 * `package` line and the `import me.tbsten.cream.*` boilerplate are owned here so every caller
 * shares one source of truth. If [block] writes nothing (every target was skipped, e.g.
 * `notCopyToObject` object-skips), no file is opened: cream emits no empty `package` + `import`
 * file (issue #113). Otherwise the real file is created and the boilerplate + buffered
 * declarations are flushed to it.
 */
internal fun CodeGenerator.createNewKotlinFile(
    dependencies: Dependencies,
    packageName: KSName,
    fileName: String,
    block: (Appendable) -> Unit,
) {
    val buffer = StringBuilder()
    block(buffer)
    val body = buffer.toString()

    if (body.isEmpty()) return

    createNewFile(
        dependencies = dependencies,
        packageName = packageName.asString(),
        fileName = fileName,
    ).bufferedWriter()
        .use {
            it.appendLine("package ${packageName.asString()}")
            it.appendLine()
            it.appendLine("import me.tbsten.cream.*")
            it.appendLine()
            it.append(body)
        }
}
