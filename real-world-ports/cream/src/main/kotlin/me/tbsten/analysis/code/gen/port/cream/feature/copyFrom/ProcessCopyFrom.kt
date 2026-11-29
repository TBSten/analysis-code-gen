package me.tbsten.analysis.code.gen.port.cream.feature.copyFrom

import me.tbsten.analysis.code.gen.port.cream.ks.Dependencies
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.validate
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyFrom
import me.tbsten.analysis.code.gen.port.cream.ProcessContext
import me.tbsten.analysis.code.gen.port.cream.core.common.CopyFromSourceAnnotation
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
import me.tbsten.analysis.code.gen.port.cream.core.copyFun.appendCopyFunction
import me.tbsten.analysis.code.gen.port.cream.util.ksp.isSealed
import me.tbsten.analysis.code.gen.port.cream.util.with

private val annotationName = CopyFrom.simpleName

context(processContext: ProcessContext)
internal fun processCopyFrom(): List<KSAnnotated> =
    with(processContext.logger, processContext.options) {
        val (copyFromTargets, invalidCopyFromTargets) =
            processContext.resolver
                .getSymbolsWithAnnotation(
                    annotationName = CopyFrom.qualifiedName,
                ).partition { it.validate() }

        copyFromTargets.forEach { target ->
            val targetDeclaration =
                target.asDeclarationOrReport(annotationName) ?: return@forEach
            val targetClass =
                targetDeclaration.resolveClassDeclarationOrReport(
                    annotationName = annotationName,
                    logger = processContext.logger,
                ) ?: return@forEach

            val copyFromAnnotations = target.annotationsOf(CopyFrom)

            // CopyFrom.sources: List<KClass<*>>. If any source cannot be resolved to a class, an error
            // has been reported and we skip this target so no partial file is emitted.
            val sourceClasses =
                copyFromAnnotations.resolveClassListOrReport("sources", annotationName, targetDeclaration) ?: return@forEach

            val generateSourceAnnotation =
                run {
                    val copyFromAnnotation =
                        copyFromAnnotations.firstOrNull() ?: return@forEach

                    CopyFromSourceAnnotation(annotation = copyFromAnnotation).also {
                        it
                            .validateFunName(
                                generatesMultipleFunctions = sourceClasses.size > 1 || targetClass.isSealed(),
                                declarationFullName = targetClass.fullName,
                                ksNode = targetDeclaration,
                            ).onInvalid { return@forEach }
                    }
                }

            processContext.codeGenerator
                .createNewKotlinFile(
                    dependencies = Dependencies(aggregating = true, targetDeclaration.containingFile!!),
                    packageName = targetClass.packageName,
                    fileName = "CopyFrom__${targetClass.underPackageName}",
                ) {
                    sourceClasses.forEach { sourceClass ->
                        it.appendCopyFunction(
                            source = sourceClass,
                            target = targetClass,
                            generateSourceAnnotation = generateSourceAnnotation,
                            findMappedSourceProperty = generateSourceAnnotation.findMappedSourceProperty,
                            isExcluded = generateSourceAnnotation.isExcluded,
                            skipsObjectTarget = generateSourceAnnotation.skipsObjectTarget(processContext.options.notCopyToObject),
                            omitPackages = omitPackagesFor(targetClass.packageName),
                        )
                    }
                }
        }

        return invalidCopyFromTargets
    }
