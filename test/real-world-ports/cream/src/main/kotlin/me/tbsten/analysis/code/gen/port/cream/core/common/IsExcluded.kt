/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/IsExcluded.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSPropertyDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSValueParameter

/**
 * Decides whether the auto-copy default matched for a TARGET constructor parameter is suppressed —
 * cream's `@Exclude` annotations, or whatever a non-annotation caller decides. A suppressed
 * parameter keeps its type but loses its `= ...` default, so it becomes required at the call site.
 *
 * Keeping this per-generation is what stops e.g. `@SealedCopy.Exclude` and `@CopyToChildren.Exclude`
 * from suppressing each other's parameters when both annotations coexist on the same sealed parent.
 *
 * A standalone type rather than a [GenerateSourceAnnotation] member so the `core` generators take
 * it as an ordinary parameter: a caller driving generation from something other than an annotation
 * supplies a lambda instead of implementing an interface.
 *
 * Parameters, in order:
 *  - `parameter` — the target constructor parameter being emitted,
 *  - `matchedProperty` — the source property [findMatchedProperty] resolved, `null` when nothing
 *    matched,
 *  - `matchedSource` — the source class `matchedProperty` came from.
 */
internal typealias IsExcluded = (
    parameter: KSValueParameter,
    matchedProperty: KSPropertyDeclaration?,
    matchedSource: KSClassDeclaration,
) -> Boolean
