/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/combineMapping/ProcessCombineMapping.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。 注釈の引数の読み取りをプロパティ参照から引数名の文字列に変更。
package me.tbsten.analysis.code.gen.port.cream.feature.combineMapping

import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.ClassKind
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.CombineMapping
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.combineFun.appendCombineToFunction
import me.tbsten.analysis.code.gen.port.cream.core.common.CombineMappingSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.MappingExcludesDirection
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.asClassDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.createNewKotlinFile
import me.tbsten.analysis.code.gen.port.cream.core.common.fullName
import me.tbsten.analysis.code.gen.port.cream.core.common.omitPackagesFor
import me.tbsten.analysis.code.gen.port.cream.core.common.reportCreamError
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveClassDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveToClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.common.warnIfMappingExcludesHaveNoEffect
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = CombineMapping.simpleName

/**
 * Data class to hold CombineMapping annotation information
 *
 * @property sourceClasses The source classes to combine from (at least 2 sources)
 * @property targetClass The target class for the mapping
 * @property rawAnnotation Raw annotation this mapping was parsed from; GSA derives KDoc / funName /
 *   property mappings from it.
 */
private data class CombineMappingInfo(
    val sourceClasses: List<KSClassDeclaration>,
    val targetClass: KSClassDeclaration,
    val rawAnnotation: KSAnnotation,
)

/**
 * Parse one `@CombineMapping` annotation into a [CombineMappingInfo]. On any user-misuse error
 * (missing `sources` / `target`, fewer than 2 sources, a non-class source, or a `target` that
 * cannot be resolved to a class), reports a clean positioned `COMPILATION_ERROR` via [logger]
 * (anchored at [annotatedDeclaration]) and returns `null` so the caller can skip the whole
 * declaration without crashing KSP.
 */
private fun parseCombineMapping(
    annotation: KSAnnotation,
    annotatedDeclaration: KSClassDeclaration,
    logger: KSPLogger,
): CombineMappingInfo? {
    val sourcesTypes =
        annotation.getArgument<List<*>>("sources")
            ?: run {
                logger.reportCombineMappingMissingSources(annotatedDeclaration)
                return null
            }

    val targetType =
        annotation.getArgument<KSType>("target")
            ?: run {
                logger.reportCombineMappingMissingTarget(annotatedDeclaration)
                return null
            }

    val sourceClasses =
        sourcesTypes.mapNotNull { sourceType ->
            (sourceType as? KSType)?.declaration?.resolveToClassDeclaration()
        }

    if (sourceClasses.size < 2) {
        logger.reportCombineMappingInsufficientSources(annotatedDeclaration, sourceClasses.size)
        return null
    }

    sourceClasses.forEach { sourceClass ->
        if (sourceClass.classKind != ClassKind.CLASS &&
            sourceClass.classKind != ClassKind.ANNOTATION_CLASS
        ) {
            logger.reportCombineMappingInvalidSourceKind(annotatedDeclaration, sourceClass)
            return null
        }
    }

    val targetClass =
        targetType.declaration.resolveClassDeclarationOrReport(
            annotationName = annotationName,
            logger = logger,
            context = "Specified in @$annotationName.target",
            ksNode = annotatedDeclaration,
        ) ?: return null

    return CombineMappingInfo(
        sourceClasses = sourceClasses,
        targetClass = targetClass,
        rawAnnotation = annotation,
    )
}

context(processContext: ProcessContext)
internal fun processCombineMapping(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (combineMappingTargets, invalidCombineMappingTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(
                    annotationName = CombineMapping.qualifiedName,
                ).partition { it.validate() }

        combineMappingTargets.forEach { target ->
            val annotatedDeclaration =
                target.asClassDeclarationOrReport(annotationName) ?: return@forEach

            // Extract all CombineMapping annotations from the target. A malformed annotation reports a
            // clean diagnostic and yields null; skip the whole declaration so no partial file is emitted.
            val rawAnnotations = target.annotationsOf(CombineMapping).toList()
            val parsedMappings =
                rawAnnotations.map { rawAnnotation ->
                    parseCombineMapping(rawAnnotation, annotatedDeclaration, processContext.logger)
                }
            if (parsedMappings.any { it == null }) return@forEach
            val combineMappings = parsedMappings.filterNotNull()

            // The `excludes` no-effect warning is evaluated once per mapping annotation (not per
            // generated function) so a sealed target's fan-out cannot duplicate it.
            combineMappings.forEach { mapping ->
                val generateSourceAnnotation =
                    CombineMappingSourceAnnotation(annotation = mapping.rawAnnotation)
                warnIfMappingExcludesHaveNoEffect(
                    originalExcludes = generateSourceAnnotation.excludes,
                    directions =
                        listOf(
                            MappingExcludesDirection(
                                sources = mapping.sourceClasses,
                                targetClass = mapping.targetClass,
                                generateSourceAnnotation = generateSourceAnnotation,
                                findMappedSourceProperty = generateSourceAnnotation.findMappedSourceProperty,
                                excludeNames = generateSourceAnnotation.excludes,
                            ),
                        ),
                    logger = processContext.logger,
                )
            }

            val mappingPackage = annotatedDeclaration.packageName
            val omitPackages = omitPackagesFor(mappingPackage)

            // Depend on every referenced source/target file plus the holder so incremental
            // processing re-runs whenever any of them changes.
            val dependencyFiles =
                (
                    combineMappings.flatMap { mapping ->
                        mapping.sourceClasses.mapNotNull { it.containingFile } +
                            listOfNotNull(mapping.targetClass.containingFile)
                    } + listOfNotNull(annotatedDeclaration.containingFile)
                ).distinct()

            processContext.codeGenerator.createNewKotlinFile(
                dependencies = Dependencies(aggregating = true, *dependencyFiles.toTypedArray()),
                packageName = mappingPackage,
                fileName = "CombineMapping__${annotatedDeclaration.underPackageName}",
            ) {
                combineMappings.forEach { mapping ->
                    val primarySource = mapping.sourceClasses.firstOrNull() ?: return@forEach
                    val otherSources = mapping.sourceClasses.drop(1)

                    val generateSourceAnnotation =
                        CombineMappingSourceAnnotation(annotation = mapping.rawAnnotation)
                    it.appendCombineToFunction(
                        primarySource = primarySource,
                        otherSources = otherSources,
                        target = mapping.targetClass,
                        generateSourceAnnotation = generateSourceAnnotation,
                        findMappedSourceProperty = generateSourceAnnotation.findMappedSourceProperty,
                        isExcluded = generateSourceAnnotation.isExcluded,
                        skipsObjectTarget = generateSourceAnnotation.skipsObjectTarget(processContext.options.notCopyToObject),
                        omitPackages = omitPackages,
                    )
                }
            }
        }

        return invalidCombineMappingTargets
    }

// ---------------------------------------------------------------------------
// Diagnostic helpers
// ---------------------------------------------------------------------------

private fun KSPLogger.reportCombineMappingMissingSources(annotatedDeclaration: KSClassDeclaration) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "sources parameter is required in @$annotationName",
            solution = "Specify at least 2 source classes in @$annotationName",
        ),
        annotatedDeclaration,
    )
}

private fun KSPLogger.reportCombineMappingMissingTarget(annotatedDeclaration: KSClassDeclaration) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "target parameter is required in @$annotationName",
            solution = "Specify target class in @$annotationName",
        ),
        annotatedDeclaration,
    )
}

private fun KSPLogger.reportCombineMappingInsufficientSources(
    annotatedDeclaration: KSClassDeclaration,
    actualCount: Int,
) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "@$annotationName requires at least 2 source classes, but got $actualCount.",
            solution = "Specify at least 2 source classes in @$annotationName.sources",
        ),
        annotatedDeclaration,
    )
}

private fun KSPLogger.reportCombineMappingInvalidSourceKind(
    annotatedDeclaration: KSClassDeclaration,
    sourceClass: KSClassDeclaration,
) {
    reportCreamError(
        InvalidCreamUsageException(
            message = "${sourceClass.fullName} (Specified in @$annotationName.sources) must be a class.",
            solution = "Specify a class in @$annotationName.sources",
        ),
        annotatedDeclaration,
    )
}
