/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/Options.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

private const val OPTION_GENERATE_COMPANION_EXTENSIONS = "me.tatarka.inject.generateCompanionExtensions"
private const val OPTION_ENABLE_JAVAX_ANNOTATIONS = "me.tatarka.inject.enableJavaxAnnotations"
private const val OPTION_USE_CLASS_REFERENCE_FOR_SCOPED_ACCESS = "me.tatarka.inject.useClassReferenceForScopeAccess"
private const val OPTION_DUMP_GRAPH = "me.tatarka.inject.dumpGraph"

data class Options(
    val generateCompanionExtensions: Boolean = false,
    val enableJavaxAnnotations: Boolean = false,
    val useClassReferenceForScopeAccess: Boolean = false,
    val dumpGraph: Boolean = false,
) {
    companion object {
        fun from(map: Map<String, String>) = Options(
            generateCompanionExtensions = map[OPTION_GENERATE_COMPANION_EXTENSIONS]?.toBoolean() ?: false,
            enableJavaxAnnotations = map[OPTION_ENABLE_JAVAX_ANNOTATIONS]?.toBoolean() ?: false,
            useClassReferenceForScopeAccess = map[OPTION_USE_CLASS_REFERENCE_FOR_SCOPED_ACCESS]?.toBoolean() ?: false,
            dumpGraph = map[OPTION_DUMP_GRAPH]?.toBoolean() ?: false,
        )
    }

    fun toMap(): Map<String, String> = mapOf(
        OPTION_GENERATE_COMPANION_EXTENSIONS to generateCompanionExtensions.toString(),
        OPTION_ENABLE_JAVAX_ANNOTATIONS to enableJavaxAnnotations.toString(),
        OPTION_USE_CLASS_REFERENCE_FOR_SCOPED_ACCESS to useClassReferenceForScopeAccess.toString(),
        OPTION_DUMP_GRAPH to dumpGraph.toString(),
    )
}