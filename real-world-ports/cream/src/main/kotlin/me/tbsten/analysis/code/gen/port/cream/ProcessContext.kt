/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/ProcessContext.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream

import me.tbsten.analysis.code.gen.port.cream.ks.CodeGenerator
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.Resolver
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions

/**
 * Per-round processing infrastructure shared by every feature entry point.
 *
 * Bundles the four cross-cutting dependencies that used to be threaded individually — [resolver]
 * was a `process()` parameter passed to each `processXxx`, [options] / [codeGenerator] / [logger]
 * were reached through the [CreamSymbolProcessor] receiver, and [logger] in particular travelled as
 * a nullable argument deep into the generators. Collecting them here lets a feature take a single
 * `context(ctx: ProcessContext)` instead of a receiver plus a [Resolver] parameter.
 *
 * [logger] is **non-null**: cream always has a logger from the KSP environment, so the generators no
 * longer carry a `KSPLogger?` fallback. The old `null` branch threw instead of reporting cleanly and
 * was unreachable (every caller threaded the environment logger), so dropping it leaves behaviour
 * unchanged — the snapshot suite stays byte-identical.
 *
 * This is leaf infrastructure: it must not depend on `feature` or `core`. The generation layer takes
 * the narrower capabilities it needs (e.g. `logger`) directly rather than the whole context.
 */
internal class ProcessContext(
    val resolver: Resolver,
    val options: CreamOptions,
    val codeGenerator: CodeGenerator,
    val logger: KSPLogger,
)
