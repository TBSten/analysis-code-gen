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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/ApplicationScanner.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.ModuleScanner.Companion.toModuleIncludes

import me.tbsten.analysis.code.gen.processor.CodegenLogger

internal class ApplicationScanner(
    val logger: CodegenLogger
) : FunctionScanner(isModuleFunction = true) {

    fun createClassApplication(element: KoinAnnotated): KoinMetaData.Application {
        val declaration = (element as KoinClass)
        val modulePackage = declaration.getPackageName().filterForbiddenKeywords()
        val applicationAnnotation = declaration.annotations.firstOrNull { it.shortName == "KoinApplication" }
        val configurations = getConfigurationScans(applicationAnnotation)
        val includes = getIncludes(applicationAnnotation)

        val name = "$element"
        val type = if (declaration.isObject) {
            KoinMetaData.ModuleType.OBJECT
        } else  {
            KoinMetaData.ModuleType.CLASS
        }

        val applicationMetadata = KoinMetaData.Application(
            packageName = modulePackage,
            name = name,
            type = type,
            configurationTags = configurations,
            visibility = declaration.visibility,
            moduleIncludes = includes
        )
        return applicationMetadata
    }

    private fun getConfigurationScans(annotation: KoinAnnotation?): Set<KoinMetaData.ConfigurationTag> {
        if (annotation == null) return defaultConfiguration()
        return configurationValue(annotation,"configurations")
    }

    private fun getIncludes(annotation: KoinAnnotation?): List<KoinMetaData.ModuleInclude>? {
        return annotation?.let {
            includedModules(annotation, "modules")
                // filter default value
                ?.filter { it.qualifiedName != "kotlin.Unit" }
                .toModuleIncludes()
        }
    }
}

