/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/sealedCopy/ProcessSealedCopy.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。 `getAnnotationsByType` を、必要な値（propertyNames・Deprecated の message と level）だけを読む `ks/` の同名の関数に変更。 enum の引数の値（`KSEnumEntryValue`）の読み取りを追加。
package me.tbsten.analysis.code.gen.port.cream.feature.sealedCopy

import me.tbsten.analysis.code.gen.port.cream.ks.isAbstract
import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.NonCopyableStrategy
import me.tbsten.analysis.code.gen.port.cream.runtime.SealedCopy
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.common.SealedCopySourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.createNewKotlinFile
import me.tbsten.analysis.code.gen.port.cream.core.common.fullName
import me.tbsten.analysis.code.gen.port.cream.core.common.funNameTemplate
import me.tbsten.analysis.code.gen.port.cream.core.common.omitPackagesFor
import me.tbsten.analysis.code.gen.port.cream.core.common.reportCreamError
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveSealedCopyFunName
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException
import me.tbsten.analysis.code.gen.port.cream.core.sealedCopy.appendSealedCopyFunction
import me.tbsten.analysis.code.gen.port.cream.core.sealedCopy.collectAbstractProperties
import me.tbsten.analysis.code.gen.port.cream.core.sealedCopy.collectSealedCopyViaErrors
import me.tbsten.analysis.code.gen.port.cream.util.ksp.collectConcreteSubclasses
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument
import me.tbsten.analysis.code.gen.port.cream.util.ksp.isSealed
import me.tbsten.analysis.code.gen.port.cream.util.lines
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = SealedCopy.simpleName

context(processContext: ProcessContext)
internal fun processSealedCopy(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (sealedCopyTargets, invalidSealedCopyTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(
                    annotationName = SealedCopy.qualifiedName,
                ).partition { it.validate() }

        sealedCopyTargets.forEach { annotated ->
            if (annotated !is KSClassDeclaration) {
                processContext.logger.reportSealedCopyNotADeclaration(annotated)
                return@forEach
            }
            if (!annotated.isSealed()) {
                processContext.logger.reportSealedCopyNotSealed(annotated)
                return@forEach
            }

            // Read directly from KSAnnotation rather than via getAnnotationsByType:
            // the typed proxy throws NoSuchElementException on AA-backed KSP2 when
            // accessing a field that wasn't given explicitly (the bare `@SealedCopy`
            // case). The raw arguments list correctly omits absent values, letting us
            // fall back to the documented defaults.
            val sealedAnnotations =
                annotated.annotations
                    .filter {
                        it.annotationType
                            .resolve()
                            .declaration.fullName == SealedCopy.qualifiedName
                    }.toList()
            if (sealedAnnotations.isEmpty()) {
                // Defensive: getSymbolsWithAnnotation matched but no SealedCopy
                // annotation could be resolved (e.g. broken classpath entry).
                return@forEach
            }

            // Resolve and validate every stacked @SealedCopy funName up front, before opening the
            // output file. @SealedCopy is @Repeatable and all variants are written to one file, so two
            // annotations that resolve to the same name would emit conflicting overloads — reject that
            // with a clear cream error instead of letting it fail at the user's compiler.
            val annotationsWithFunName =
                sealedAnnotations.map { sealedAnnotation ->
                    sealedAnnotation to
                        resolveSealedCopyFunName(
                            funNameTemplate = sealedAnnotation.funNameTemplate(),
                            sealedClass = annotated,
                            options = processContext.options,
                        )
                }
            val duplicateFunName =
                annotationsWithFunName
                    .groupingBy { (_, funName) -> funName }
                    .eachCount()
                    .entries
                    .firstOrNull { it.value > 1 }
                    ?.key
            if (duplicateFunName != null) {
                processContext.logger.reportSealedCopyDuplicateFunName(annotated, duplicateFunName)
                return@forEach
            }

            // Warn for @SealedCopy.Exclude on non-abstract properties (no-op: they are not in copy())
            annotated
                .getAllProperties()
                .filter { !it.isAbstract() && it.annotationsOf(SealedCopy.Exclude).any() }
                .forEach { prop ->
                    processContext.logger.warn(
                        "@Exclude on '${prop.simpleName.asString()}' has no effect: not a matched property",
                        prop,
                    )
                }

            // Validate @SealedCopy.Via delegates once per sealed class, not inside
            // appendSealedCopyFunction: @SealedCopy is @Repeatable and each occurrence appends its
            // own function, so validating per occurrence would report the same errors once per
            // stacked annotation. A signature-mismatched delegate would generate a call that
            // infinitely recurses (StackOverflowError) or fails at the user's compiler, so report
            // positioned COMPILATION_ERRORs and generate nothing for this sealed class.
            val abstractProperties = annotated.collectAbstractProperties()
            val viaErrors =
                annotated
                    .collectConcreteSubclasses()
                    .flatMap { it.collectSealedCopyViaErrors(abstractProperties) }
                    .toList()
            if (viaErrors.isNotEmpty()) {
                viaErrors.forEach { processContext.logger.error(it.message, it.node) }
                return@forEach
            }

            processContext.codeGenerator
                .createNewKotlinFile(
                    dependencies =
                        Dependencies(
                            aggregating = true,
                            annotated.containingFile!!,
                        ),
                    packageName = annotated.packageName,
                    fileName = "SealedCopy__${annotated.underPackageName}",
                ) {
                    annotationsWithFunName.forEach { (sealedAnnotation, funName) ->
                        val nonCopyableStrategy =
                            sealedAnnotation
                                .getArgument<Any>("nonCopyableStrategy")
                                ?.toNonCopyableStrategy()
                                ?: NonCopyableStrategy.ERROR

                        // Pass the raw per-occurrence annotation: @SealedCopy is @Repeatable and each
                        // occurrence is its own variant, so GSA must read kdoc/visibility/funName from
                        // *this* occurrence rather than a `getAnnotationsByType().first()` proxy.
                        it.appendSealedCopyFunction(
                            sealedClass = annotated,
                            funName = funName,
                            nonCopyableStrategy = nonCopyableStrategy,
                            omitPackages = omitPackagesFor(annotated.packageName),
                            generateSourceAnnotation = SealedCopySourceAnnotation(annotation = sealedAnnotation),
                        )
                    }
                }
        }

        return invalidSealedCopyTargets
    }

// ---------------------------------------------------------------------------
// Diagnostic helpers — each encapsulates one user-misuse error so call sites
// stay concise and the message text lives in exactly one place.
// ---------------------------------------------------------------------------

private fun KSPLogger.reportSealedCopyNotADeclaration(annotated: KSAnnotated) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "@$annotationName must be applied to a sealed class/interface.",
            solution = "Please apply @$annotationName to a `sealed class` or `sealed interface`.",
        ),
        annotated,
    )
}

private fun KSPLogger.reportSealedCopyNotSealed(annotated: KSClassDeclaration) {
    // Avoid `fullName`, which throws UnknownCreamException when qualifiedName is null
    // (e.g. local/anonymous declarations) and would mask this InvalidCreamUsageException.
    val displayName = annotated.qualifiedName?.asString() ?: annotated.simpleName.asString()
    reportCreamError(
        InvalidCreamUsageException(
            message =
                "@$annotationName must be applied to a sealed class/interface, " +
                    "but $displayName is not sealed.",
            solution = "Make $displayName a `sealed class` or `sealed interface`.",
        ),
        annotated,
    )
}

private fun KSPLogger.reportSealedCopyDuplicateFunName(
    annotated: KSClassDeclaration,
    duplicateFunName: String,
) {
    val displayName = annotated.qualifiedName?.asString() ?: annotated.simpleName.asString()
    reportCreamError(
        InvalidCreamUsageException(
            message =
                lines(
                    "@$annotationName on $displayName generates more than one function named \"$duplicateFunName\".",
                    "Stacked @$annotationName annotations are written to one file, so each must produce a distinct name.",
                ),
            solution =
                lines(
                    "Give each @$annotationName a distinct funName, e.g. funName = \"copyOrNull\".",
                ),
        ),
        annotated,
    )
}

/**
 * Read an annotation argument's value (as returned by KSP — typically a `KSType` or
 * `KSClassDeclaration` for enum entries, but [Enum] / [String] are also accepted as a
 * defensive fallback) and resolve it to a [NonCopyableStrategy] entry. Returns `null`
 * when the value's simple name does not match any entry.
 */
private fun Any.toNonCopyableStrategy(): NonCopyableStrategy? {
    val entryName =
        when (this) {
            is me.tbsten.analysis.code.gen.port.cream.ks.KSEnumEntryValue -> simpleName
            is KSClassDeclaration -> simpleName.asString()
            is KSType -> declaration.simpleName.asString()
            is Enum<*> -> name
            is String -> this
            else -> return null
        }
    return runCatching { NonCopyableStrategy.valueOf(entryName) }.getOrNull()
}
