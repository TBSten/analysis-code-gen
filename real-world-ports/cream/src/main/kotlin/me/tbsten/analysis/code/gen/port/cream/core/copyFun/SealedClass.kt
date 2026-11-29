/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/copyFun/SealedClass.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.copyFun

import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.common.FindMappedSourceProperty
import me.tbsten.analysis.code.gen.port.cream.core.common.GenerateSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.IsExcluded
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions

context(options: CreamOptions, logger: KSPLogger)
internal fun Appendable.appendCopyToSealedClassFunction(
    source: KSClassDeclaration,
    targetClass: KSClassDeclaration,
    generateSourceAnnotation: GenerateSourceAnnotation,
    findMappedSourceProperty: FindMappedSourceProperty,
    isExcluded: IsExcluded,
    skipsObjectTarget: Boolean,
    omitPackages: List<String>,
) {
    // A sealed target only ever produces copy functions whose receiver is the original [source]
    // (the receiver class threaded through the recursion), reaching every transitive concrete
    // leaf. Intermediate sealed nodes are never used as a receiver. Each leaf re-enters
    // appendCopyFunction with the same [skipsObjectTarget], so object leaves are skipped/kept
    // consistently across the whole hierarchy.
    //
    // The leaf KDoc is attributed to the declaration carrying the triggering annotation — the
    // source for @CopyTo / @CopyToChildren but the target/holder for @CopyFrom / @CopyMapping
    // (issue #144) — which the KDoc generator reads from [generateSourceAnnotation] itself
    // ([GenerateSourceAnnotation.annotatedDeclaration]).
    targetClass.getSealedSubclasses().forEach { subclass ->
        appendCopyFunction(
            source,
            subclass,
            generateSourceAnnotation,
            findMappedSourceProperty,
            isExcluded,
            skipsObjectTarget,
            omitPackages,
        )
    }
}
