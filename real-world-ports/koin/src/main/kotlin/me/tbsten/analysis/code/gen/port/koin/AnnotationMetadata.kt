/*
 * Copyright 2017-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/metadata/AnnotationMetadata.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.KoinMetaData.ConfigurationTag.Companion.DEFAULT

import java.util.*

internal interface DefinitionAnnotation {
    val keyword: String
    val import: String?
    val parentKeyword: DefinitionAnnotation?
    val annotationSimpleName : String
    val annotationQualifiedName : String
}

internal data class DefinitionClassAnnotation(
    override val keyword: String,
    override val import: String? = null,
    val annotationType: String,
    override val parentKeyword: DefinitionAnnotation? = null,
) :DefinitionAnnotation {
    override val annotationSimpleName: String = annotationType.substringAfterLast(".")
    override val annotationQualifiedName: String = annotationType
}

internal data class DefinitionNamedAnnotation(
    override val keyword: String,
    override val import: String? = null,
    override val annotationSimpleName: String,
    override val annotationQualifiedName: String,
    override val parentKeyword: DefinitionAnnotation? = null,
) :DefinitionAnnotation

internal val SINGLE = DefinitionClassAnnotation("single", annotationType = "org.koin.core.annotation.Single")
internal val SINGLETON = DefinitionNamedAnnotation("single", null, "Singleton","jakarta.inject.Singleton")
internal val JAVAX_SINGLETON = DefinitionNamedAnnotation("single", null, "Singleton","javax.inject.Singleton")
internal val FACTORY = DefinitionClassAnnotation("factory", annotationType = "org.koin.core.annotation.Factory")
internal val INJECT = DefinitionNamedAnnotation("factory", null, "Inject","jakarta.inject.Inject")
internal val JAVAX_INJECT = DefinitionNamedAnnotation("factory", null, "Inject","javax.inject.Inject")
internal val SCOPE = DefinitionClassAnnotation("scoped", annotationType = "org.koin.core.annotation.Scope")
internal val SCOPED = DefinitionClassAnnotation("scoped", annotationType = "org.koin.core.annotation.Scoped")

@Deprecated("To be use with KOIN_VIEWMODEL")
internal val KOIN_VIEWMODEL_ANDROID = DefinitionClassAnnotation("viewModel", "org.koin.androidx.viewmodel.dsl.viewModel", "org.koin.android.annotation.KoinViewModel")
internal val KOIN_VIEWMODEL = DefinitionClassAnnotation("viewModel", "org.koin.core.module.dsl.viewModel", "org.koin.android.annotation.KoinViewModel")

internal val KOIN_WORKER = DefinitionClassAnnotation("worker", "org.koin.androidx.workmanager.dsl.worker", "org.koin.android.annotation.KoinWorker")

internal val DEFINITION_ANNOTATION_LIST = listOf(SINGLE, SINGLETON, JAVAX_SINGLETON, FACTORY, INJECT, JAVAX_INJECT, SCOPE, SCOPED, KOIN_VIEWMODEL, KOIN_WORKER) + SCOPE_ARCHETYPES_LIST

internal val DEFINITION_ANNOTATION_LIST_TYPES = DEFINITION_ANNOTATION_LIST.map { it.annotationQualifiedName }
internal val DEFINITION_ANNOTATION_LIST_NAMES = DEFINITION_ANNOTATION_LIST.map { it.annotationSimpleName.lowercase(Locale.getDefault()) }
internal val DEFINITION_ANNOTATION_MAP = DEFINITION_ANNOTATION_LIST.associate { it.annotationSimpleName to it }

internal val SCOPE_DEFINITION_ANNOTATION_LIST = listOf(SCOPED, FACTORY,INJECT, KOIN_VIEWMODEL, KOIN_WORKER) + SCOPE_ARCHETYPES_LIST
internal val SCOPE_DEFINITION_ANNOTATION_LIST_NAMES = SCOPE_DEFINITION_ANNOTATION_LIST.map { it.annotationSimpleName.lowercase(Locale.getDefault()) }


internal fun isValidAnnotation(s: String): Boolean = s.lowercase(Locale.getDefault()) in DEFINITION_ANNOTATION_LIST_NAMES
internal fun isValidScopeExtraAnnotation(s: String): Boolean = s.lowercase(Locale.getDefault()) in SCOPE_DEFINITION_ANNOTATION_LIST_NAMES
internal fun isScopeAnnotation(s: String): Boolean = s.equals(SCOPE.annotationSimpleName, ignoreCase = true)

internal fun getExtraScopeAnnotation(annotations: Map<String, KoinAnnotation>): DefinitionAnnotation? {
    val key = annotations.keys.firstOrNull { k -> isValidScopeExtraAnnotation(k) }
    val definitionAnnotation = when (key) {
        SCOPED.annotationSimpleName -> SCOPED
        FACTORY.annotationSimpleName -> FACTORY
        KOIN_VIEWMODEL.annotationSimpleName -> KOIN_VIEWMODEL
        KOIN_WORKER.annotationSimpleName -> KOIN_WORKER
        else -> null
    }
    return definitionAnnotation
}

internal fun declaredBindings(annotation: KoinAnnotation?): List<KoinDeclaration>? {
    if (annotation == null) return null
    else {
        val declaredBindingsTypes = annotation.arguments.firstOrNull { it.name == "binds" }?.value as? List<KoinType>?
        return declaredBindingsTypes?.map { it.declaration }
    }
}

internal fun List<KoinDeclaration>.hasDefaultUnitValue() : Boolean {
    return size == 1 && first().simpleName == "Unit"
}

internal fun includedModules(annotation: KoinAnnotation, fieldName : String = "includes"): List<KoinDeclaration>? {
    val declaredBindingsTypes = annotation.arguments.firstOrNull { it.name == fieldName }?.value as? List<KoinType>?
    return declaredBindingsTypes?.map { it.declaration }
}

internal fun componentsScanValue(annotation: KoinAnnotation): Set<KoinMetaData.Module.ComponentScan> {
    val values = extractValueStringList(annotation) ?: return setOf(KoinMetaData.Module.ComponentScan(""))
    return values.map { KoinMetaData.Module.ComponentScan(it.trim()) }.toSet()
}

internal fun configurationValue(annotation: KoinAnnotation, field : String =  "value"): Set<KoinMetaData.ConfigurationTag> {
    val values = extractValueStringList(annotation, DEFAULT.name, field)
    return if (values == null || values.isEmpty() || values == arrayListOf("")) {
        defaultConfiguration()
    } else {
        values.map { KoinMetaData.ConfigurationTag(it.trim()) }.toSet()
    }
}

@Suppress("UNCHECKED_CAST")
private fun extractValueStringList(annotation: KoinAnnotation, defaultValue : String = "", fieldName : String = "value"): List<String>? {
    val csValue = annotation.arguments.firstOrNull { arg -> arg.name == fieldName }?.value
    val csValueList = csValue as? List<String>
    val values = if (csValueList?.isEmpty() == true) listOf(defaultValue) else csValueList
    return values
}

internal fun isCreatedAtStart(annotation: KoinAnnotation): Boolean? {
    return annotation.arguments.firstOrNull { it.name == "createdAtStart" }?.value as? Boolean
}
