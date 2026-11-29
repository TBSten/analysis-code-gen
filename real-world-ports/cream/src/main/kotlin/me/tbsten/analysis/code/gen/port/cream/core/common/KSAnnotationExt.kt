/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/KSAnnotationExt.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の引数の読み取りをプロパティ参照から引数名の文字列に変更。 `KClass` の引数を `CreamAnnotation` に変更。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotated
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.runtime.KDoc
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument

/**
 * Annotations on this symbol whose type resolves to [annotationClass]. Keeps every
 * occurrence, so `@Repeatable` annotations are all returned.
 */
internal fun KSAnnotated.annotationsOf(annotationClass: CreamAnnotation): Sequence<KSAnnotation> =
    annotations.filter {
        it.annotationType
            .resolve()
            .declaration.fullName == annotationClass.qualifiedName
    }

/**
 * Flatten a `List<KClass<*>>` annotation argument (e.g. `targets` / `sources`) across
 * all of these annotations into the referenced [KSType]s.
 */
internal fun Sequence<KSAnnotation>.classListArgument(name: String): Sequence<KSType> =
    flatMap { annotation ->
        annotation.arguments
            .filter { it.name?.asString() == name }
            .map { it.value }
            .filterIsInstance<List<KSType>>()
            .flatten()
    }

/**
 * Resolve a `List<KClass<*>>` annotation argument (e.g. `targets` / `sources`) to a list of
 * [KSClassDeclaration]s, reporting a clean positioned `COMPILATION_ERROR` and returning `null` when
 * any entry cannot be resolved to a class. On `null` the caller MUST skip the whole declaration
 * (e.g. `?: return@forEach`) so no partial file is emitted.
 *
 * Each diagnostic is anchored at [anchorDeclaration] (the annotated source/target) and its context
 * reads "Specified in @<annotation>.<argument> of <declaration>", matching the per-entry message
 * used by [resolveClassDeclarationOrReport].
 */
context(logger: KSPLogger)
internal fun Sequence<KSAnnotation>.resolveClassListOrReport(
    argumentName: String,
    annotationSimpleName: String,
    anchorDeclaration: KSDeclaration,
): List<KSClassDeclaration>? {
    val resolved =
        classListArgument(argumentName)
            .map { it.declaration }
            .map { declaration ->
                declaration.resolveClassDeclarationOrReport(
                    annotationName = annotationSimpleName,
                    logger = logger,
                    context = "Specified in @$annotationSimpleName.$argumentName of ${anchorDeclaration.fullName}",
                    ksNode = anchorDeclaration,
                )
            }.toList()
    return if (resolved.any { it == null }) null else resolved.filterNotNull()
}

/**
 * Extract the `properties` argument (a list of `@...Map(source =, target =)` instances)
 * into (sourceProperty -> targetProperty) pairs. Entries missing either end are skipped;
 * returns empty when the argument is absent.
 */
internal fun KSAnnotation.extractPropertyMappings(): List<Pair<String, String>> {
    val properties =
        getArgument<List<*>>("properties")
            ?: return emptyList()
    return properties.mapNotNull { mapping ->
        val mapAnnotation = mapping as? KSAnnotation ?: return@mapNotNull null
        val sourceProperty = mapAnnotation.getArgument<String>("source")
        val targetProperty = mapAnnotation.getArgument<String>("target")
        if (sourceProperty != null && targetProperty != null) {
            sourceProperty to targetProperty
        } else {
            null
        }
    }
}

/**
 * Extract the `excludes` argument (`@CopyMapping` / `@CombineMapping`): generated (target-side)
 * parameter names whose auto-copy default is dropped. Returns empty when the argument is absent.
 */
internal fun KSAnnotation.extractExcludes(): List<String> =
    getArgument<List<*>>("excludes")
        ?.filterIsInstance<String>()
        ?: emptyList()

/**
 * Extract `kdoc` argument (a [me.tbsten.cream.KDoc] annotation instance) into a
 * (description, examples) pair. Returns empty when the argument is absent or empty.
 */
internal fun KSAnnotation.extractKDoc(): Pair<String, List<String>> {
    val kdocAnnotation =
        getArgument<KSAnnotation>("kdoc")
            ?: return "" to emptyList()
    val description = kdocAnnotation.getArgument<String>("description") ?: ""
    val examples =
        kdocAnnotation
            .getArgument<List<*>>("examples")
            ?.filterIsInstance<String>()
            ?: emptyList()
    return description to examples
}
