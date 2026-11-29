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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/ext/KspExt.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import java.util.ArrayList

internal fun KoinAnnotated.getKoinAnnotations(): Map<String, KoinAnnotation> {
    return annotations
        .filter { isValidAnnotation(it.shortName) }
        .map { annotation -> Pair(annotation.shortName, annotation) }
        .toMap()
}

internal fun Map<String, KoinAnnotation>.getScopeAnnotation(): Pair<String, KoinAnnotation>? {
    return firstNotNullOfOrNull { (name, annotation) ->
        if (isScopeAnnotation(name)) Pair(name, annotation) else null
    }
}

internal fun List<KoinArgument>.getScope(): KoinMetaData.Scope {
    val scopeKClassType: KoinType? = firstOrNull { it.name == "value" }?.value as? KoinType
    val scopeStringType: String? = firstOrNull { it.name == "name" }?.value as? String
    return scopeKClassType?.let {
        val type = it.declaration
        if (type.simpleName != "Unit") {
            KoinMetaData.Scope.ClassScope(type)
        } else null
    }
        ?: scopeStringType?.let { KoinMetaData.Scope.StringScope(it) }
        ?: error("Scope annotation needs parameters: either type value or name")
}

internal data class ScopeDataValues(
    val scopeData: KoinMetaData.Scope,
    val extraAnnotationDefinition: DefinitionAnnotation?
)

internal fun getAnnotationScopeData(annotation: KoinAnnotation, annotations : Map<String, KoinAnnotation>): ScopeDataValues {
    val annotationName = annotation.shortName
    return if (annotationName in SCOPE_ARCHETYPES_LIST_NAMES) {
        val annotation = SCOPE_ARCHETYPES_MAP[annotationName] ?: error("can't find $annotationName in Scope Archetypes Annotations")
        ScopeDataValues(KoinMetaData.Scope.ArchetypeScope(annotation.keyword), SCOPED.copy(parentKeyword = annotation))
    } else {
        val scopeData : KoinMetaData.Scope = annotation.arguments.getScope()
        val extraAnnotationDefinition = getExtraScopeAnnotation(annotations)
        ScopeDataValues(scopeData, extraAnnotationDefinition)
    }
}

internal fun List<KoinArgument>.getNamed(): KoinMetaData.Named {
    val namedKClassType: KoinType? = firstOrNull { it.name == "type" }?.value as? KoinType
    val namedStringType: String? = firstOrNull { it.name == "value" }?.value as? String
    return namedKClassType?.let {
        val type = it.declaration
        if (type.simpleName != "Unit") {
            KoinMetaData.Named.ClassNamed(type)
        } else null
    }
            ?: namedStringType?.let { KoinMetaData.Named.StringNamed(it) }
            ?: error("Named annotation needs parameters: either type value or name")
}

internal fun List<KoinArgument>.getQualifier(): KoinMetaData.Qualifier {
    val qualifierKClassType: KoinType? = firstOrNull { it.name == "value" }?.value as? KoinType
    val qualifierStringType: String? = firstOrNull { it.name == "name" }?.value as? String
    return qualifierKClassType?.let {
        val type = it.declaration
        if (type.simpleName != "Unit") {
            KoinMetaData.Qualifier.ClassQualifier(type)
        } else null
    }
            ?: qualifierStringType?.let { KoinMetaData.Qualifier.StringQualifier(it) }
            ?: error("Qualifier annotation needs parameters: either type value or name")
}

private val qualifierAnnotations = listOf("Named","Qualifier")
//private val qualifierAnnotations = listOf(
//    Named::class.simpleName,
//    Qualifier::class.simpleName,
//    jakarta.inject.Qualifier::class.simpleName,
//    jakarta.inject.Named::class.simpleName
//)

internal fun KoinAnnotation.hasQualifier(): Boolean {
    val annotationName = shortName
    return annotationName in qualifierAnnotations || annotationTypeAnnotationNames.any { it in qualifierAnnotations }
}

internal fun KoinAnnotation.getQualifier(): String? {
    return when(shortName){
        "Named" -> arguments.getNamed().getValue()
        "Qualifier" -> arguments.getQualifier().getValue()
        else -> {
            val baseName = qualifiedName
            val args = arguments.joinToString("_") { arg ->
                "${arg.name}_${arg.value}"
            }
            if (args.isNotEmpty()) "${baseName}_$args" else baseName
        }
    }
}

internal fun KoinAnnotated.getQualifier(): String? {
    val qualifierAnnotation = annotations.firstOrNull { it.hasQualifier() }
    return qualifierAnnotation?.getQualifier()
}

internal fun List<KoinParameter>.getParameters(): List<KoinMetaData.DefinitionParameter> {
    return map { param -> getParameter(param) }
}

private fun getParameter(param: KoinParameter): KoinMetaData.DefinitionParameter {
    // Get the first annotation that is not a Provided annotation
    // The [Provided] annotation will be evaluated when making the dependency graph.
    val annotations = param.annotations
    val firstAnnotation = annotations.filter { it.shortName != "Provided" }.firstOrNull()
    val firstAnnotationName = firstAnnotation?.shortName
    val firstAnnotationValue = firstAnnotation?.arguments?.getValueArgument()

    val paramName = param.name
    val resolvedType: KoinType = param.type
    val isNullable = resolvedType.isMarkedNullable
    val hasDefault = param.hasDefault
    val resolvedTypeString = resolvedType.toString()

    val isList = resolvedTypeString.startsWith("List<")
    val isLazy = resolvedTypeString.startsWith("Lazy<")

    return when (firstAnnotationName) {
        "InjectedParam" -> KoinMetaData.DefinitionParameter.ParameterInject(name = paramName, isNullable = isNullable, hasDefault = hasDefault,type = resolvedType)
        "Property" -> KoinMetaData.DefinitionParameter.Property(name = paramName, value = firstAnnotationValue, isNullable, hasDefault = hasDefault,type = resolvedType)
        else -> {
            val kind = when {
                isList -> KoinMetaData.DependencyKind.List
                isLazy -> KoinMetaData.DependencyKind.Lazy
                else -> KoinMetaData.DependencyKind.SingleValue
            }
            val qualifierAnnotation = annotations.firstOrNull { it.hasQualifier() }
            val qualifier = qualifierAnnotation?.getQualifier()

            val scopeAnnotation = annotations.firstOrNull { it.shortName == "ScopeId" }
            val scopeIdValue = scopeAnnotation?.arguments?.getScope()?.getValue()

            val isKoinScope = resolvedType.declaration.qualifiedName == "org.koin.core.scope.Scope"

            KoinMetaData.DefinitionParameter.Dependency(name = paramName, qualifier = if (!isList) qualifier else null, hasDefault = hasDefault, kind = kind, isNullable = isNullable, type = resolvedType, alreadyProvided = hasProvidedAnnotation(param), scopeId = scopeIdValue, isKoinScope = isKoinScope)
        }
    }
}

internal fun List<KoinArgument>.getValueArgument(): String? {
    return firstOrNull { a -> a.name == "value" }?.value as? String?
}

internal fun List<KoinArgument>.getArray(fieldName : String): ArrayList<String>? {
    return firstOrNull { a -> a.name == fieldName }?.value as? ArrayList<String>?
}

internal fun List<KoinArgument>.getScopeArgument(): String? {
    return firstOrNull { a -> a.name == "scope" }?.value as? String?
}

internal fun List<KoinArgument>.getArgument(name : String): String? {
    return firstOrNull { a -> a.name == name }?.value as? String?
}

internal fun KoinClass.getPackageName() : String = packageName


internal fun String.filterForbiddenKeywords() : String{
    return split(".").joinToString(".") {
        if (it in forbiddenKeywords) "`$it`" else it
    }
}

private fun hasProvidedAnnotation(param: KoinParameter): Boolean {
    return param.annotations.any { it.shortName == "Provided" }
}
