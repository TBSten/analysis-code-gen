/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/combineTo/ProcessCombineTo.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。
package me.tbsten.analysis.code.gen.port.cream.feature.combineTo

import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.CombineTo
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.combineFun.appendCombineToFunction
import me.tbsten.analysis.code.gen.port.cream.core.common.CombineToSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.asDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.createNewKotlinFile
import me.tbsten.analysis.code.gen.port.cream.core.common.fullName
import me.tbsten.analysis.code.gen.port.cream.core.common.funNameTemplate
import me.tbsten.analysis.code.gen.port.cream.core.common.omitPackagesFor
import me.tbsten.analysis.code.gen.port.cream.core.common.onInvalid
import me.tbsten.analysis.code.gen.port.cream.core.common.reportCreamError
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveClassDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveClassListOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveToClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.common.validateFunName
import me.tbsten.analysis.code.gen.port.cream.core.common.warnIfSourceExcludeHasNoEffect
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = CombineTo.simpleName

private data class CombineToSourceEntry(
    val sourceDeclaration: KSDeclaration,
    val annotation: KSAnnotation,
)

private class TargetSourcesMapForCombineTo : MutableMap<KSClassDeclaration, MutableList<CombineToSourceEntry>> by mutableMapOf() {
    fun put(
        targetClass: KSClassDeclaration,
        entry: CombineToSourceEntry,
    ) {
        getOrPut(targetClass) { mutableListOf() }.add(entry)
    }
}

context(processContext: ProcessContext)
internal fun processCombineTo(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (combineToTargets, invalidCombineToTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(
                    annotationName = CombineTo.qualifiedName,
                ).partition { it.validate() }

        // Group source classes by their target classes
        val targetToSourcesMap = TargetSourcesMapForCombineTo()

        combineToTargets.forEach { target ->
            val sourceDeclaration =
                target.asDeclarationOrReport(annotationName) ?: return@forEach
            val sourceClass =
                sourceDeclaration.resolveClassDeclarationOrReport(
                    annotationName = annotationName,
                    logger = processContext.logger,
                ) ?: return@forEach

            val combineToAnnotations = target.annotationsOf(CombineTo)

            // CombineTo.targets: List<KClass<*>>. If any target cannot be resolved to a class, an error
            // has been reported and we skip this source so no partial file is emitted.
            val targetClasses =
                combineToAnnotations.resolveClassListOrReport("targets", annotationName, sourceDeclaration) ?: return@forEach

            // @CombineTo is NOT @Repeatable: it lists its targets in a single `vararg targets`. Listing
            // the same target twice (`@CombineTo(Foo::class, Foo::class)`) is an unambiguous user
            // mistake — cream would write the same generated file twice and crash with a
            // FileAlreadyExistsException (a KSP INTERNAL_ERROR). Reject it up front with a clean
            // positioned diagnostic and skip generating for this source so no partial file is left
            // behind (issue #101). The source declaration carries the file/line for IDE navigation.
            val duplicateTargets =
                targetClasses
                    .groupingBy { it }
                    .eachCount()
                    .filterValues { it > 1 }
                    .keys
            if (duplicateTargets.isNotEmpty()) {
                val duplicateNames = duplicateTargets.joinToString(", ") { it.fullName }
                processContext.logger.error(
                    InvalidCreamUsageException(
                        message =
                            "Duplicate target $duplicateNames in @$annotationName of ${sourceClass.fullName}.",
                        solution = "Remove the duplicate target from @$annotationName (list each target at most once).",
                    ).message.orEmpty(),
                    sourceDeclaration,
                )
                return@forEach
            }

            val combineToAnnotation =
                combineToAnnotations.firstOrNull() ?: return@forEach
            val generateSourceAnnotation =
                CombineToSourceAnnotation(annotation = combineToAnnotation).also { gsa ->
                    gsa
                        .validateFunName(
                            generatesMultipleFunctions = targetClasses.size > 1,
                            declarationFullName = sourceClass.fullName,
                            ksNode = sourceDeclaration,
                        ).onInvalid { return@forEach }
                }

            // Warn ONCE per source for @CombineTo.Exclude properties that match no parameter in ANY of
            // this source's target classes. Computed here (per source, union of all targets) rather than
            // inside the per-(target, source) generation loop below — doing it there duplicated the
            // warning once per target and falsely warned for a property matched in a sibling target.
            val allTargetParams = targetClasses.flatMap { it.primaryConstructor?.parameters.orEmpty() }
            sourceClass.getAllProperties().forEach { prop ->
                prop.warnIfSourceExcludeHasNoEffect(
                    allTargetParams,
                    sourceClass,
                    generateSourceAnnotation,
                    generateSourceAnnotation.findMappedSourceProperty,
                    processContext.logger,
                )
            }

            // Group source classes by target class
            targetClasses.forEach { targetClass ->
                targetToSourcesMap.put(
                    targetClass,
                    CombineToSourceEntry(
                        sourceDeclaration = sourceDeclaration,
                        annotation = combineToAnnotation,
                    ),
                )
            }
        }

        // For each target class, generate copy functions for each source class
        targetToSourcesMap.forEach { (targetClass, sourceEntries) ->
            sourceEntries.forEach { sourceEntry ->
                val sourceDeclaration = sourceEntry.sourceDeclaration
                val sourceClass = sourceDeclaration.resolveToClassDeclaration()!!
                val otherSourceClasses =
                    sourceEntries
                        .filter { it.sourceDeclaration != sourceDeclaration }
                        .map { it.sourceDeclaration.resolveToClassDeclaration()!! }

                val generateSourceAnnotation = CombineToSourceAnnotation(annotation = sourceEntry.annotation)

                processContext.codeGenerator
                    .createNewKotlinFile(
                        dependencies = Dependencies(aggregating = true, sourceDeclaration.containingFile!!),
                        packageName = sourceClass.packageName,
                        fileName = "CombineTo__${sourceClass.underPackageName}__${targetClass.underPackageName}",
                    ) {
                        // Generate combine function with multiple sources
                        it.appendCombineToFunction(
                            primarySource = sourceClass,
                            otherSources = otherSourceClasses,
                            target = targetClass,
                            generateSourceAnnotation = generateSourceAnnotation,
                            findMappedSourceProperty = generateSourceAnnotation.findMappedSourceProperty,
                            isExcluded = generateSourceAnnotation.isExcluded,
                            skipsObjectTarget = generateSourceAnnotation.skipsObjectTarget(processContext.options.notCopyToObject),
                            omitPackages = omitPackagesFor(sourceClass.packageName),
                        )
                    }
            }
        }

        return invalidCombineToTargets
    }
