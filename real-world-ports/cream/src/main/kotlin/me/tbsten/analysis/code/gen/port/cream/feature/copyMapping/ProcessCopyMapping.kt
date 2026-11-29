/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/copyMapping/ProcessCopyMapping.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。 注釈の引数の読み取りをプロパティ参照から引数名の文字列に変更。
package me.tbsten.analysis.code.gen.port.cream.feature.copyMapping

import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyMapping
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.common.CopyMappingSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.MappingExcludesDirection
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.asClassDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.createNewKotlinFile
import me.tbsten.analysis.code.gen.port.cream.core.common.fullName
import me.tbsten.analysis.code.gen.port.cream.core.common.isValid
import me.tbsten.analysis.code.gen.port.cream.core.common.omitPackagesFor
import me.tbsten.analysis.code.gen.port.cream.core.common.reportCreamError
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveClassDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.common.validateFunName
import me.tbsten.analysis.code.gen.port.cream.core.common.warnIfMappingExcludesHaveNoEffect
import me.tbsten.analysis.code.gen.port.cream.core.copyFun.appendCopyFunction
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument
import me.tbsten.analysis.code.gen.port.cream.util.ksp.isSealed
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = CopyMapping.simpleName

/**
 * Data class to hold CopyMapping annotation information
 *
 * @property sourceClass The source class for the mapping
 * @property targetClass The target class for the mapping
 * @property canReverse Whether bidirectional mapping is enabled
 * @property rawAnnotation Raw annotation this mapping was parsed from; GSA derives KDoc / funName /
 *   property mappings from it.
 */
private data class CopyMappingInfo(
    val sourceClass: KSClassDeclaration,
    val targetClass: KSClassDeclaration,
    val canReverse: Boolean,
    val rawAnnotation: KSAnnotation,
)

/**
 * Parse one `@CopyMapping` annotation into a [CopyMappingInfo]. On any user-misuse error (missing
 * `source` / `target`, or a `source` / `target` that cannot be resolved to a class), reports a
 * clean positioned `COMPILATION_ERROR` via [logger] (anchored at [annotatedDeclaration]) and
 * returns `null` so the caller can skip the whole declaration without crashing KSP.
 */
private fun parseCopyMapping(
    annotation: KSAnnotation,
    annotatedDeclaration: KSClassDeclaration,
    logger: KSPLogger,
): CopyMappingInfo? {
    val sourceType =
        annotation.getArgument<KSType>("source")
            ?: run {
                logger.reportCopyMappingMissingSource(annotatedDeclaration)
                return null
            }

    val targetType =
        annotation.getArgument<KSType>("target")
            ?: run {
                logger.reportCopyMappingMissingTarget(annotatedDeclaration)
                return null
            }

    val canReverse =
        annotation.getArgument<Boolean>("canReverse")
            ?: false

    val sourceClass =
        sourceType.declaration.resolveClassDeclarationOrReport(
            annotationName = annotationName,
            logger = logger,
            context = "Specified in @$annotationName.source",
            ksNode = annotatedDeclaration,
        ) ?: return null

    val targetClass =
        targetType.declaration.resolveClassDeclarationOrReport(
            annotationName = annotationName,
            logger = logger,
            context = "Specified in @$annotationName.target",
            ksNode = annotatedDeclaration,
        ) ?: return null

    return CopyMappingInfo(
        sourceClass = sourceClass,
        targetClass = targetClass,
        canReverse = canReverse,
        rawAnnotation = annotation,
    )
}

context(processContext: ProcessContext)
internal fun processCopyMapping(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (copyMappingTargets, invalidCopyMappingTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(
                    annotationName = CopyMapping.qualifiedName,
                ).partition { it.validate() }

        copyMappingTargets.forEach { target ->
            val annotatedDeclaration =
                target.asClassDeclarationOrReport(annotationName) ?: return@forEach

            // Extract all CopyMapping annotations from the target. A malformed annotation reports a
            // clean diagnostic and yields null; skip the whole declaration so no partial file is emitted.
            val rawAnnotations = target.annotationsOf(CopyMapping).toList()
            val parsedMappings =
                rawAnnotations.map { rawAnnotation ->
                    parseCopyMapping(rawAnnotation, annotatedDeclaration, processContext.logger)
                }
            if (parsedMappings.any { it == null }) return@forEach
            val copyMappings = parsedMappings.filterNotNull()

            // Fail fast (before opening any output file) when a plain-literal funName would
            // produce more than one colliding function. Mirrors CopyTo/CopyFrom, which guard before
            // createNewKotlinFile so a rejected funName never leaves a partial generated file.
            val allFunNamesOk =
                copyMappings.all { mapping ->
                    CopyMappingSourceAnnotation(annotation = mapping.rawAnnotation)
                        .validateFunName(
                            generatesMultipleFunctions = mapping.canReverse || mapping.targetClass.isSealed(),
                            declarationFullName = annotatedDeclaration.fullName,
                            ksNode = annotatedDeclaration,
                        ).isValid
                }
            if (!allFunNamesOk) return@forEach

            // The `excludes` no-effect warning is evaluated once per mapping annotation across
            // BOTH directions (not per generated function): a `canReverse` reverse pass or a
            // sealed target's per-leaf fan-out must not duplicate it, and the message must name
            // the entry as the user wrote it, never its Map-translated reverse spelling.
            copyMappings.forEach { mapping ->
                val forward = CopyMappingSourceAnnotation(annotation = mapping.rawAnnotation)
                val directions =
                    buildList {
                        add(
                            MappingExcludesDirection(
                                sources = listOf(mapping.sourceClass),
                                targetClass = mapping.targetClass,
                                generateSourceAnnotation = forward,
                                findMappedSourceProperty = forward.findMappedSourceProperty,
                                excludeNames = forward.excludes,
                            ),
                        )
                        if (mapping.canReverse) {
                            val reverse =
                                CopyMappingSourceAnnotation(
                                    annotation = mapping.rawAnnotation,
                                    reversed = true,
                                )
                            add(
                                MappingExcludesDirection(
                                    sources = listOf(mapping.targetClass),
                                    targetClass = mapping.sourceClass,
                                    generateSourceAnnotation = reverse,
                                    findMappedSourceProperty = reverse.findMappedSourceProperty,
                                    excludeNames = reverse.excludes,
                                ),
                            )
                        }
                    }
                warnIfMappingExcludesHaveNoEffect(
                    originalExcludes = forward.excludes,
                    directions = directions,
                    logger = processContext.logger,
                )
            }

            val mappingPackage = annotatedDeclaration.packageName
            val omitPackages = omitPackagesFor(mappingPackage)

            // Depend on every referenced source/target file plus the holder so incremental
            // processing re-runs whenever any of them changes.
            val dependencyFiles =
                (
                    copyMappings.flatMap {
                        listOfNotNull(it.sourceClass.containingFile, it.targetClass.containingFile)
                    } + listOfNotNull(annotatedDeclaration.containingFile)
                ).distinct()

            processContext.codeGenerator.createNewKotlinFile(
                dependencies = Dependencies(aggregating = true, *dependencyFiles.toTypedArray()),
                packageName = mappingPackage,
                fileName = "CopyMapping__${annotatedDeclaration.underPackageName}",
            ) {
                copyMappings.forEach { mapping ->
                    val forward = CopyMappingSourceAnnotation(annotation = mapping.rawAnnotation)
                    it.appendCopyFunction(
                        source = mapping.sourceClass,
                        target = mapping.targetClass,
                        generateSourceAnnotation = forward,
                        findMappedSourceProperty = forward.findMappedSourceProperty,
                        isExcluded = forward.isExcluded,
                        skipsObjectTarget = forward.skipsObjectTarget(processContext.options.notCopyToObject),
                        omitPackages = omitPackages,
                    )

                    if (mapping.canReverse) {
                        // The reverse function shares the same annotation; `reversed` swaps
                        // each (source -> target) property mapping for this direction.
                        val reverse =
                            CopyMappingSourceAnnotation(
                                annotation = mapping.rawAnnotation,
                                reversed = true,
                            )
                        it.appendCopyFunction(
                            source = mapping.targetClass,
                            target = mapping.sourceClass,
                            generateSourceAnnotation = reverse,
                            findMappedSourceProperty = reverse.findMappedSourceProperty,
                            isExcluded = reverse.isExcluded,
                            skipsObjectTarget = reverse.skipsObjectTarget(processContext.options.notCopyToObject),
                            omitPackages = omitPackages,
                        )
                    }
                }
            }
        }

        return invalidCopyMappingTargets
    }

// ---------------------------------------------------------------------------
// Diagnostic helpers
// ---------------------------------------------------------------------------

private fun KSPLogger.reportCopyMappingMissingSource(annotatedDeclaration: KSClassDeclaration) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "source parameter is required in @$annotationName",
            solution = "Specify source class in @$annotationName",
        ),
        annotatedDeclaration,
    )
}

private fun KSPLogger.reportCopyMappingMissingTarget(annotatedDeclaration: KSClassDeclaration) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "target parameter is required in @$annotationName",
            solution = "Specify target class in @$annotationName",
        ),
        annotatedDeclaration,
    )
}
