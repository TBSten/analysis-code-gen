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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/ModuleScanner.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.CodegenLogger

internal class ModuleScanner(
    val logger: CodegenLogger
) : FunctionScanner(isModuleFunction = true) {

    fun createClassModule(element: KoinAnnotated): KoinMetaData.Module {
        val declaration = (element as KoinClass)
        val modulePackage = declaration.getPackageName().filterForbiddenKeywords()
        val annotations = declaration.annotations
        val includes = getIncludedModules(annotations)
        val isCreatedAtStart = getIsCreatedAtStart(annotations)
        val componentsScan = getComponentsScan(annotations)
        val configurations = getConfigurations(annotations)
        val isExpect = declaration.isExpect
        val isActual = declaration.isActual

        val name = "$element"
        val type = if (declaration.isObject) {
            KoinMetaData.ModuleType.OBJECT
        } else  {
            KoinMetaData.ModuleType.CLASS
        }

        val moduleMetadata = KoinMetaData.Module(
            packageName = modulePackage,
            name = name,
            type = type,
            componentsScan = componentsScan,
            configurationTags = configurations,
            includes = includes.toModuleIncludes(),
            isCreatedAtStart = isCreatedAtStart,
            visibility = declaration.visibility,
            isExpect = isExpect,
            isActual = isActual
        )

        val annotatedFunctions = declaration.getAllFunctions()
            .filter {
                it.annotations.map { a -> a.shortName }.any { a -> isValidAnnotation(a) }
            }
            .toList()

        val definitions = annotatedFunctions.mapNotNull { addFunctionDefinition(it) }
        moduleMetadata.definitions += definitions

        return moduleMetadata
    }

    private fun getIncludedModules(annotations: List<KoinAnnotation>) : List<KoinDeclaration>? {
        val module = annotations.firstOrNull { it.shortName == "Module" }
        return module?.let { includedModules(it) }
    }

    private fun getIsCreatedAtStart(annotations: List<KoinAnnotation>) : Boolean? {
        val module = annotations.firstOrNull { it.shortName == "Module" }
        return module?.let { isCreatedAtStart(it) }
    }

    private fun getComponentsScan(annotations: List<KoinAnnotation>): Set<KoinMetaData.Module.ComponentScan> {
        val componentScan = annotations.firstOrNull { it.shortName == "ComponentScan" }
        if (componentScan == null) return emptySet()
        return componentScan.let(::componentsScanValue)
    }

    private fun getConfigurations(annotations: List<KoinAnnotation>): Set<KoinMetaData.ConfigurationTag>? {
        val configuration = annotations.firstOrNull { it.shortName == "Configuration" }
        if (configuration == null) return null
        return configuration.let(::configurationValue)
    }

    private fun addFunctionDefinition(element: KoinAnnotated): KoinMetaData.Definition? {
        val ksFunctionDeclaration = (element as KoinFunction)
        val packageName = ksFunctionDeclaration.packageName.filterForbiddenKeywords()
        val returnedType = ksFunctionDeclaration.returnType?.declaration?.simpleName?.toString()
        val qualifier = ksFunctionDeclaration.getQualifier()

        return returnedType?.let {
            val functionName = ksFunctionDeclaration.simpleName
            val annotations = element.getKoinAnnotations()
            val scopeAnnotation = annotations.getScopeAnnotation()

            return if (scopeAnnotation != null){
                declareDefinition(scopeAnnotation.first, scopeAnnotation.second, packageName, qualifier, functionName, ksFunctionDeclaration, annotations)
            } else {
                annotations.firstNotNullOf { (annotationName, annotation) ->
                    declareDefinition(annotationName, annotation, packageName, qualifier, functionName, ksFunctionDeclaration, annotations)
                }
            }
        }
    }

    companion object {

        fun List<KoinDeclaration>?.toModuleIncludes(): List<KoinMetaData.ModuleInclude>? {
            return this?.map {
                it.mapModuleInclude()
            }
        }

        private fun KoinDeclaration.mapModuleInclude(): KoinMetaData.ModuleInclude {
            return KoinMetaData.ModuleInclude(packageName, simpleName, isExpect, isActual, isObject)
        }
    }
}

