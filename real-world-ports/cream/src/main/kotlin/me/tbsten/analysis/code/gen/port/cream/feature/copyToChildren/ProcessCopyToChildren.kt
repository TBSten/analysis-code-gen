/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/feature/copyToChildren/ProcessCopyToChildren.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。
package me.tbsten.analysis.code.gen.port.cream.feature.copyToChildren

import me.tbsten.analysis.code.gen.port.cream.ks.isAbstract
import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.ClassKind
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyToChildren
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.common.CopyToChildrenSourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.createNewKotlinFile
import me.tbsten.analysis.code.gen.port.cream.core.common.fullName
import me.tbsten.analysis.code.gen.port.cream.core.common.omitPackagesFor
import me.tbsten.analysis.code.gen.port.cream.core.common.onInvalid
import me.tbsten.analysis.code.gen.port.cream.core.common.reportCreamError
import me.tbsten.analysis.code.gen.port.cream.core.common.underPackageName
import me.tbsten.analysis.code.gen.port.cream.core.common.validateFunName
import me.tbsten.analysis.code.gen.port.cream.core.copyFun.appendCopyFunction
import me.tbsten.analysis.code.gen.port.cream.core.error.InvalidCreamUsageException
import me.tbsten.analysis.code.gen.port.cream.util.ksp.collectConcreteSubclasses
import me.tbsten.analysis.code.gen.port.cream.util.ksp.isSealed
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = CopyToChildren.simpleName

context(processContext: ProcessContext)
internal fun processCopyToChildren(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (copyToChildrenTargets, invalidCopyToChildrenTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(
                    annotationName = CopyToChildren.qualifiedName,
                ).partition { it.validate() }

        copyToChildrenTargets.forEach { copyToChildren ->
            if (copyToChildren !is KSClassDeclaration) {
                processContext.logger.reportCopyToChildrenNotADeclaration(copyToChildren)
                return@forEach
            }

            if (!copyToChildren.isSealed()) {
                processContext.logger.reportCopyToChildrenNotSealed(copyToChildren)
                return@forEach
            }

            val sourceSealedClass = copyToChildren
            val targetClasses = sourceSealedClass.getSealedSubclasses().toList()

            // GSA holds the raw annotation; its skipsObjectTarget() reads the @CopyToChildren
            // notCopyToObject argument, falling back to the cream.notCopyToObject option when unset.
            // Its funNameTemplate getter reads the @CopyToChildren funName argument, resolved per leaf.
            val generateSourceAnnotation =
                CopyToChildrenSourceAnnotation(
                    annotation = sourceSealedClass.annotationsOf(CopyToChildren).firstOrNull() ?: return@forEach,
                )

            // @CopyToChildren fans out to every *transitive* concrete leaf (recursing through
            // intermediate sealed nodes), and object leaves are dropped when notCopyToObject is on.
            // A plain-literal funName only collides when MORE THAN ONE of those leaves actually
            // becomes a function, so look at the real generated set — mirroring the generation loop
            // below — rather than the direct children (which would over-reject a hierarchy whose
            // single sealed child has just one concrete leaf, or whose surplus leaves are all
            // suppressed objects). drop(1).any() answers "are there at least two" by short-circuiting
            // at the second generated leaf instead of counting them all.
            val notCopyToObject = generateSourceAnnotation.skipsObjectTarget(processContext.options.notCopyToObject)
            val generatesMultipleFunctions =
                sourceSealedClass
                    .collectConcreteSubclasses()
                    .filterNot { leaf -> notCopyToObject && leaf.classKind == ClassKind.OBJECT }
                    .drop(1)
                    .any()
            generateSourceAnnotation
                .validateFunName(
                    generatesMultipleFunctions = generatesMultipleFunctions,
                    declarationFullName = sourceSealedClass.fullName,
                    ksNode = sourceSealedClass,
                ).onInvalid { return@forEach }

            // Warn for @CopyToChildren.Exclude on non-abstract properties (no-op: not in generated copy functions)
            sourceSealedClass
                .getAllProperties()
                .filter { !it.isAbstract() && it.annotationsOf(CopyToChildren.Exclude).any() }
                .forEach { prop ->
                    processContext.logger.warn(
                        "@Exclude on '${prop.simpleName.asString()}' has no effect: not a matched property",
                        prop,
                    )
                }

            processContext.codeGenerator
                .createNewKotlinFile(
                    dependencies =
                        Dependencies(
                            aggregating = true,
                            sourceSealedClass.containingFile!!,
                        ),
                    packageName = sourceSealedClass.packageName,
                    fileName = "CopyToChildren__${sourceSealedClass.underPackageName}",
                ) {
                    targetClasses.forEach { targetClass ->
                        // generate sourceClass to sourceClass copy function
                        it.appendCopyFunction(
                            source = sourceSealedClass,
                            target = targetClass,
                            generateSourceAnnotation = generateSourceAnnotation,
                            findMappedSourceProperty = generateSourceAnnotation.findMappedSourceProperty,
                            isExcluded = generateSourceAnnotation.isExcluded,
                            skipsObjectTarget = notCopyToObject,
                            omitPackages = omitPackagesFor(sourceSealedClass.packageName),
                        )
                    }
                }
        }

        return invalidCopyToChildrenTargets
    }

// ---------------------------------------------------------------------------
// Diagnostic helpers
// ---------------------------------------------------------------------------

private fun KSPLogger.reportCopyToChildrenNotADeclaration(annotated: KSAnnotated) {
    reportCreamError(
        InvalidCreamUsageException(
            message =
                "@$annotationName annotation must be applied to a sealed class/interface." +
                    if (annotated is KSDeclaration) {
                        annotated.simpleName.asString() + " is not sealed class/interface"
                    } else {
                        ""
                    },
            solution = (annotated as? KSDeclaration)?.let { "Make ${it.fullName} a sealed class/interface." },
        ),
        annotated,
    )
}

private fun KSPLogger.reportCopyToChildrenNotSealed(annotated: KSClassDeclaration) {
    // Avoid `fullName`, which throws UnknownCreamException when qualifiedName is null
    // (e.g. local/anonymous declarations) and would mask this InvalidCreamUsageException.
    val displayName = annotated.qualifiedName?.asString() ?: annotated.simpleName.asString()
    reportCreamError(
        InvalidCreamUsageException(
            message =
                "@$annotationName annotation must be applied to a sealed class/interface, " +
                    "but $displayName is not sealed (classKind: ${annotated.classKind}).",
            solution = "Make $displayName a sealed class/interface.",
        ),
        annotated,
    )
}
