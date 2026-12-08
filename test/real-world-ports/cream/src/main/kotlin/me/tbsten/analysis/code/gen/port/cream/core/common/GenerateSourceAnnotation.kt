/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/GenerateSourceAnnotation.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 `getAnnotationsByType` を、必要な値（propertyNames・Deprecated の message と level）だけを読む `ks/` の同名の関数に変更。 `KClass` の引数を `CreamAnnotation` に変更。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyVisibility

/**
 * Identifies the source annotation that triggered a generation and exposes the user-facing metadata
 * cream needs while emitting the function (KDoc / visibility / funName template), plus the two
 * annotation-scoped rules that are decided once per generated function rather than per parameter:
 * which ineffective `@Exclude` to warn about, and whether an `object` target is skipped.
 *
 * The per-parameter rules — `.Map` resolution and `@Exclude` handling — are deliberately NOT on this
 * interface. They travel as standalone [FindMappedSourceProperty] / [IsExcluded] values, which the
 * `core` generators take as ordinary parameters, so a caller that does not drive generation from an
 * annotation at all can supply its own behaviour without implementing this interface. cream's own
 * implementations expose them as plain properties of the same names.
 *
 * Every metadata value is derived from the raw [KSAnnotation] via the core/common extract helpers
 * ([extractKDoc] / [copyVisibilityArgument] / [funNameTemplate]). Reading from the raw annotation
 * — rather than a typed `getAnnotationsByType` proxy — is intentional:
 *  - the AA-backed KSP2 proxy throws `NoSuchElementException` for a field left at its default,
 *    whereas the raw `arguments` list simply omits it and the helpers fall back to the documented
 *    defaults (so no `runCatching` guard is needed), and
 *  - it lets a feature processor hand each instance the *specific* occurrence it is generating for,
 *    which a single typed proxy cannot express for a `@Repeatable` annotation.
 *
 * This interface is deliberately NOT sealed: the rules below are resolved by polymorphic dispatch
 * rather than by an exhaustive `when`, so an implementation defined outside this package plugs into
 * the same generators. Every rule has a "does nothing special" default, so an implementation only
 * overrides the ones its annotation actually needs.
 *
 * cream's own eight implementations live next to this file: [CopyToSourceAnnotation] /
 * [CopyFromSourceAnnotation] / [CopyToChildrenSourceAnnotation] / [SealedCopySourceAnnotation] in
 * `CopySourceAnnotation.kt`, [CombineToSourceAnnotation] / [CombineFromSourceAnnotation] in
 * `CombineSourceAnnotation.kt`, and [CopyMappingSourceAnnotation] /
 * [CombineMappingSourceAnnotation] in `MappingSourceAnnotation.kt`.
 */
internal interface GenerateSourceAnnotation {
    /** Raw annotation occurrence this generation was triggered by. */
    val annotation: KSAnnotation

    /** Simple name of the annotation, e.g. `"CopyTo"`; used in the generated KDoc. */
    val annotationSimpleName: String get() = annotation.shortName.asString()

    /**
     * The declaration the triggering [annotation] is attached to: the source for source-side
     * annotations (`@CopyTo` / `@CopyToChildren`) and the target/holder for target-side ones
     * (`@CopyFrom` / `@CopyMapping`). Generated KDoc attributes the function to this declaration
     * (issue #144), so it is read straight from the annotation's enclosing node instead of being
     * threaded through every generator as a separate parameter.
     */
    val annotatedDeclaration: KSDeclaration
        get() =
            annotation.parent as? KSDeclaration
                ?: error("@$annotationSimpleName is not attached to a declaration")

    /** User-provided KDoc description (`kdoc.description`); empty when absent. */
    val kdocDescription: String get() = annotation.extractKDoc().first

    /** User-provided KDoc examples (`kdoc.examples`); empty when absent. */
    val kdocExamples: List<String> get() = annotation.extractKDoc().second

    /** Visibility modifier for the generated function; [CopyVisibility.INHERIT] when absent. */
    val visibility: CopyVisibility get() = annotation.copyVisibilityArgument()

    /** Function-name template for the generated function; the derived default when absent. */
    val funNameTemplate: String get() = annotation.funNameTemplate()

    /**
     * The TARGET-side `@Exclude` annotation (placed on a constructor parameter) whose ineffective
     * use this annotation reports via [warnIfTargetExcludeHasNoEffect]. `null` — the default —
     * means no such warning is emitted for this annotation.
     */
    val warnedTargetExcludeAnnotation: CreamAnnotation? get() = null

    /**
     * The SOURCE-side `@Exclude` annotation (placed on a source property) whose ineffective use
     * this annotation reports via [warnIfSourceExcludeHasNoEffect]. `null` — the default — means no
     * such warning is emitted for this annotation, either because it is not source-side or because
     * the warning is emitted elsewhere.
     */
    val warnedSourceExcludeAnnotation: CreamAnnotation? get() = null

    /**
     * Whether an `object` target is skipped instead of getting a copy function that returns the
     * singleton. [notCopyToObjectOption] is the `cream.notCopyToObject` build option, offered so an
     * annotation that exposes its own control can defer to it when the user leaves that control
     * unset.
     *
     * Defaults to `false`: an annotation that names its (possibly `object`) target explicitly
     * always generates.
     */
    fun skipsObjectTarget(notCopyToObjectOption: Boolean): Boolean = false
}
