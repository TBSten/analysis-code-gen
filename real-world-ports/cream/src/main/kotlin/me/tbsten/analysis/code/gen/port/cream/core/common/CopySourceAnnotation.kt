/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/CopySourceAnnotation.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。 `KClass` の引数を `CreamAnnotation` に変更。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyFrom
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyTo
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyToChildren

/**
 * [GenerateSourceAnnotation] for `@CopyTo`.
 *
 * Source-side: both `@CopyTo.Map` and `@CopyTo.Exclude` are read from the SOURCE class, at the
 * property site first and then at the matching primary-constructor parameter (see
 * [findSourcePropertyWithCopyToMapAnnotation] for why the second site is needed).
 */
internal data class CopyToSourceAnnotation(
    override val annotation: KSAnnotation,
) : GenerateSourceAnnotation {
    val findMappedSourceProperty: FindMappedSourceProperty =
        { parameter, source, parameterName, accepts ->
            parameter.findSourcePropertyWithCopyToMapAnnotation(source, parameterName, accepts)
        }

    val isExcluded: IsExcluded =
        { _, matchedProperty, matchedSource ->
            matchedProperty?.isSourcePropertyExcluded(matchedSource, CopyTo.Exclude) == true
        }

    override val warnedSourceExcludeAnnotation: CreamAnnotation
        get() = CopyTo.Exclude
}

/**
 * [GenerateSourceAnnotation] for `@CopyFrom`.
 *
 * Target-side: `@CopyFrom.Map` and `@CopyFrom.Exclude` sit on the TARGET constructor parameter, so
 * the exclude check needs no matched source property at all.
 */
internal data class CopyFromSourceAnnotation(
    override val annotation: KSAnnotation,
) : GenerateSourceAnnotation {
    val findMappedSourceProperty: FindMappedSourceProperty =
        { parameter, source, _, accepts ->
            parameter.findSourcePropertyWithCopyFromMapAnnotation(source, accepts)
        }

    val isExcluded: IsExcluded =
        { parameter, _, _ ->
            parameter.annotationsOf(CopyFrom.Exclude).any()
        }

    override val warnedTargetExcludeAnnotation: CreamAnnotation
        get() = CopyFrom.Exclude
}

/**
 * [GenerateSourceAnnotation] for `@CopyToChildren`.
 *
 * Source-side, but PROPERTY-site only: a sealed parent's abstract property has no constructor
 * parameter, so neither `@CopyToChildren.Map` nor `@CopyToChildren.Exclude` needs the second
 * lookup the `@CopyTo` pair does.
 *
 * `@CopyToChildren` is also the only cream annotation with a `notCopyToObject` argument, controlling
 * whether object subtypes of the sealed hierarchy get a copy function. The argument reads as `null`
 * when the user left it unset, and [skipsObjectTarget] then defers to the `cream.notCopyToObject`
 * option.
 *
 * Its unmatched `@Exclude` is warned elsewhere, so [warnedSourceExcludeAnnotation] stays `null`.
 */
internal data class CopyToChildrenSourceAnnotation(
    override val annotation: KSAnnotation,
) : GenerateSourceAnnotation {
    private val notCopyToObject: Boolean? get() = annotation.notCopyToObject()

    val findMappedSourceProperty: FindMappedSourceProperty =
        { parameter, source, parameterName, accepts ->
            parameter.findSourcePropertyWithCopyToChildrenMapAnnotation(source, parameterName, accepts)
        }

    val isExcluded: IsExcluded =
        { _, matchedProperty, _ ->
            matchedProperty?.annotationsOf(CopyToChildren.Exclude)?.any() == true
        }

    override fun skipsObjectTarget(notCopyToObjectOption: Boolean): Boolean = notCopyToObject ?: notCopyToObjectOption
}

/**
 * [GenerateSourceAnnotation] for `@SealedCopy`.
 *
 * Every generation rule keeps its default, and it supplies no [FindMappedSourceProperty] /
 * [IsExcluded] at all: `@SealedCopy` never resolves defaults through [findMatchedProperty] (its
 * `Map` has Via-parameter semantics handled in `core/sealedCopy`), and its `@Exclude` is applied in
 * `appendSealedCopyHeader`.
 */
internal data class SealedCopySourceAnnotation(
    override val annotation: KSAnnotation,
) : GenerateSourceAnnotation
