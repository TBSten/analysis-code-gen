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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/ClassComponentScanner.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.KoinCodeGenerator.Companion.LOGGER

import me.tbsten.analysis.code.gen.processor.CodegenLogger

internal class ClassComponentScanner(
    val logger: CodegenLogger,
) {
    fun createClassDefinition(element: KoinAnnotated): KoinMetaData.Definition {
        val ksClassDeclaration = (element as KoinClass)
        val parent = ksClassDeclaration.parentDeclaration?.simpleName
        val packageName = (ksClassDeclaration.getPackageName() + (parent?.let { ".$it" } ?: "")).filterForbiddenKeywords()
        val className = ksClassDeclaration.simpleName
        val qualifier = ksClassDeclaration.getQualifier()
        val annotations = element.getKoinAnnotations()
        val scopeAnnotation = annotations.getScopeAnnotation()

        // Handle only class annotation
        val isMonitored = element.annotations.firstOrNull { it.shortName == "Monitor" } != null

        if (isMonitored){
            println("Koin monitoring active for '$className'")
        }

        return if (scopeAnnotation != null){
            createClassDefinition(scopeAnnotation.second, ksClassDeclaration, scopeAnnotation.first, packageName, qualifier, className, annotations,isMonitored)
        } else {
            annotations.firstNotNullOfOrNull { (annotationName, annotation) ->
                createClassDefinition(annotation, ksClassDeclaration, annotationName, packageName, qualifier, className, annotations,isMonitored)
            } ?: createClassDefinition(null, ksClassDeclaration, null, packageName, qualifier, className, annotations,isMonitored)
            // Case of @Inject on constructor class
        }
    }

    private fun createClassDefinition(
        annotation: KoinAnnotation?,
        ksClassDeclaration: KoinClass,
        annotationName: String?,
        packageName: String,
        qualifier: String?,
        className: String,
        annotations: Map<String, KoinAnnotation> = emptyMap(),
        isMonitored : Boolean,
    ): KoinMetaData.Definition.ClassDefinition {
        val declaredBindings = declaredBindings(annotation)
        val defaultBindings = ksClassDeclaration.superTypes.map { it.declaration }.toList()
        val forceDeclaredBindings = declaredBindings?.hasDefaultUnitValue() == false && declaredBindings.isNotEmpty()
        val allBindings: List<KoinDeclaration> = if (forceDeclaredBindings) declaredBindings else defaultBindings

        val ctorParams = ksClassDeclaration.primaryConstructorParameters?.getParameters()

        val isExpect = ksClassDeclaration.isExpect
        val isActual = ksClassDeclaration.isActual

        val foundAnnotation = DEFINITION_ANNOTATION_MAP[annotationName] ?: if (annotation == null) INJECT else null
        return if (foundAnnotation == null){
            error("Unknown annotation type: $annotationName")
        } else {
            // single case
            val createdAtStart: Boolean? = annotation?.arguments?.firstOrNull { it.name == "createdAtStart" }?.value as Boolean?
            // scope case
            val scopeValues = if (annotation != null && (foundAnnotation == SCOPE || foundAnnotation in SCOPE_ARCHETYPES_LIST)) getAnnotationScopeData(annotation, annotations) else null
            val scopeData = scopeValues?.scopeData
            val extraAnnotationDefinition = scopeValues?.extraAnnotationDefinition

            KoinMetaData.Definition.ClassDefinition(
                packageName = packageName,
                qualifier = qualifier,
                isCreatedAtStart = createdAtStart,
                className = className,
                constructorParameters = ctorParams ?: emptyList(),
                bindings = allBindings,
                keyword = extraAnnotationDefinition ?: foundAnnotation,
                scope = scopeData,
                isExpect = isExpect,
                isActual = isActual,
                isMonitored = isMonitored
            )
        }
    }
}