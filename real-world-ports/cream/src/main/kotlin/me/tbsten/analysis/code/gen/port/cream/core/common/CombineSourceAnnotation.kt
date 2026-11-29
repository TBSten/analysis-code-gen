/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/CombineSourceAnnotation.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。 `KClass` の引数を `CreamAnnotation` に変更。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.runtime.CombineFrom
import me.tbsten.analysis.code.gen.port.cream.runtime.CombineTo

/**
 * [GenerateSourceAnnotation] for `@CombineTo`.
 *
 * The combine-side mirror of [CopyToSourceAnnotation]: `@CombineTo.Map` and `@CombineTo.Exclude`
 * are read from the SOURCE class at the property site first, then at the matching
 * primary-constructor parameter.
 */
internal data class CombineToSourceAnnotation(
    override val annotation: KSAnnotation,
) : GenerateSourceAnnotation {
    val findMappedSourceProperty: FindMappedSourceProperty =
        { parameter, source, parameterName, accepts ->
            parameter.findSourcePropertyWithCombineToMapAnnotation(source, parameterName, accepts)
        }

    val isExcluded: IsExcluded =
        { _, matchedProperty, matchedSource ->
            matchedProperty?.isSourcePropertyExcluded(matchedSource, CombineTo.Exclude) == true
        }

    override val warnedSourceExcludeAnnotation: CreamAnnotation
        get() = CombineTo.Exclude

    /**
     * The combine family has no per-annotation object control, so the `cream.notCopyToObject`
     * option decides directly. (The copy family differs: only `@CopyToChildren` consults it, and
     * every other copy annotation names its possibly-`object` target explicitly.)
     */
    override fun skipsObjectTarget(notCopyToObjectOption: Boolean): Boolean = notCopyToObjectOption
}

/**
 * [GenerateSourceAnnotation] for `@CombineFrom`.
 *
 * `@CombineFrom.Map` accepts BOTH placements — on the target parameter naming source properties,
 * or on the source side naming target parameters — so [findMappedSourceProperty] tries the target
 * site first and falls back to the source site. `@CombineFrom.Exclude` is target-side only.
 *
 * `@CombineFrom` is `@Repeatable`; each occurrence generates its own combine function, so KDoc /
 * visibility / funName all derive from *that* occurrence's raw [annotation] (no cross-occurrence
 * merge).
 */
internal data class CombineFromSourceAnnotation(
    override val annotation: KSAnnotation,
) : GenerateSourceAnnotation {
    val findMappedSourceProperty: FindMappedSourceProperty =
        { parameter, source, parameterName, accepts ->
            parameter.findSourcePropertyWithCombineFromMapAnnotationOnTarget(source, accepts)
                ?: parameter.findSourcePropertyWithCombineFromMapAnnotationOnSource(source, parameterName, accepts)
        }

    val isExcluded: IsExcluded =
        { parameter, _, _ ->
            parameter.annotationsOf(CombineFrom.Exclude).any()
        }

    override val warnedTargetExcludeAnnotation: CreamAnnotation
        get() = CombineFrom.Exclude

    /**
     * The combine family has no per-annotation object control, so the `cream.notCopyToObject`
     * option decides directly. (The copy family differs: only `@CopyToChildren` consults it, and
     * every other copy annotation names its possibly-`object` target explicitly.)
     */
    override fun skipsObjectTarget(notCopyToObjectOption: Boolean): Boolean = notCopyToObjectOption
}
