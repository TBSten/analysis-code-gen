/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/copyTo/ProcessCopyTo.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。
package me.tbsten.analysis.code.gen.port.cream.feature.copyTo

import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSValueParameter
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyTo
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.common.CopyToSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.FindMappedSourceProperty
import me.tbsten.analysis.code.gen.port.cream.core.common.GenerateSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.asDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.createNewKotlinFile
import me.tbsten.analysis.code.gen.port.cream.core.common.fullName
import me.tbsten.analysis.code.gen.port.cream.core.common.omitPackagesFor
import me.tbsten.analysis.code.gen.port.cream.core.common.onInvalid
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveClassDeclarationOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveClassListOrReport
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.common.validateFunName
import me.tbsten.analysis.code.gen.port.cream.core.common.warnIfSourceExcludeHasNoEffect
import me.tbsten.analysis.code.gen.port.cream.core.copyFun.appendCopyFunction
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions
import me.tbsten.analysis.code.gen.port.cream.util.ksp.isSealed
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = CopyTo.simpleName

context(processContext: ProcessContext)
internal fun processCopyTo(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (copyToTargets, invalidCopyToTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(annotationName = CopyTo.qualifiedName)
                .partition { it.validate() }

        copyToTargets.forEach { target ->
            val sourceDeclaration = target.asDeclarationOrReport(annotationName) ?: return@forEach
            val sourceClass =
                sourceDeclaration.resolveClassDeclarationOrReport(
                    annotationName = annotationName,
                    logger = processContext.logger,
                ) ?: return@forEach

            val copyToAnnotations = target.annotationsOf(CopyTo)

            // CopyTo.targets: List<KClass<*>>. If any target cannot be resolved to a class, an error has
            // been reported and we skip this source so no partial file is emitted.
            val targetClasses =
                copyToAnnotations.resolveClassListOrReport("targets", annotationName, sourceDeclaration)
                    ?: return@forEach

            val copyToAnnotation =
                copyToAnnotations.firstOrNull() ?: return@forEach

            val generateSourceAnnotation =
                CopyToSourceAnnotation(annotation = copyToAnnotation).also { gsa ->
                    gsa
                        .validateFunName(
                            generatesMultipleFunctions = targetClasses.size > 1 || targetClasses.any { it.isSealed() },
                            declarationFullName = sourceClass.fullName,
                            ksNode = sourceDeclaration,
                        ).onInvalid { return@forEach }
                }

            warnIneffectiveCopyToExcludes(
                sourceClass,
                targetClasses,
                generateSourceAnnotation,
                generateSourceAnnotation.findMappedSourceProperty,
            )

            processContext.codeGenerator
                .createNewKotlinFile(
                    dependencies = Dependencies(aggregating = true, sourceDeclaration.containingFile!!),
                    packageName = sourceClass.packageName,
                    fileName = "CopyTo__${sourceClass.underPackageName}",
                ) {
                    targetClasses.forEach { targetClass ->
                        // generate sourceClass to sourceClass copy function
                        it.appendCopyFunction(
                            source = sourceClass,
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
        return invalidCopyToTargets
    }

/**
 * Warn for each `@CopyTo.Exclude` placed on a source property that matches no target constructor
 * parameter — there the exclude has no effect. Sealed interface targets have no primary constructor,
 * so they are expanded to their concrete subclasses' parameters (mirroring the fan-out done by
 * appendCopyToSealedClassFunction).
 */
context(options: CreamOptions, logger: KSPLogger)
private fun warnIneffectiveCopyToExcludes(
    sourceClass: KSClassDeclaration,
    targetClasses: List<KSClassDeclaration>,
    generateSourceAnnotation: GenerateSourceAnnotation,
    findMappedSourceProperty: FindMappedSourceProperty,
) {
    val allTargetParams: List<KSValueParameter> =
        targetClasses.flatMap { target ->
            if (target.isSealed()) {
                target
                    .getSealedSubclasses()
                    .flatMap { it.primaryConstructor?.parameters.orEmpty() }
                    .toList()
            } else {
                target.primaryConstructor?.parameters.orEmpty()
            }
        }
    sourceClass.getAllProperties().forEach { prop ->
        prop.warnIfSourceExcludeHasNoEffect(
            allTargetParams,
            sourceClass,
            generateSourceAnnotation,
            findMappedSourceProperty,
            logger,
        )
    }
}
