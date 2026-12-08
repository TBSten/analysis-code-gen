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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/DefinitionWriterFactory.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.ModuleWriter.Companion.MODULE_INSTANCE

import java.io.OutputStream

internal class DefinitionWriterFactory(
    fileStream: OutputStream,
    tagResolver: TagResolver
) {
    private val writer = DefinitionWriter(fileStream,tagResolver)

    fun writeDefinition(
        definition : KoinMetaData.Definition,
        module: KoinMetaData.Module? = null,
        isExternal : Boolean? = null
    ) {
        return when (definition) {
            is KoinMetaData.Definition.FunctionDefinition -> {
                if (definition.isClassFunction) {
                    if (module?.type?.isObject == true) {
                        val modulePath = "${module.packageName}.${module.name}"
                        // Object Class function
                        writer.writeDefinition(definition, prefix = "$modulePath.${definition.functionName}", isExternalDefinition = isExternal ?: false)
                    } else {
                        // Module function
                        writer.writeDefinition(definition, prefix = "$MODULE_INSTANCE.${definition.functionName}")
                    }
                } else {
                    // Pure Function
                    writer.writeDefinition(definition, prefix = "${definition.packageNamePrefix}${definition.functionName}", isExternalDefinition = isExternal ?: false)
                }
            }

            // Class
            is KoinMetaData.Definition.ClassDefinition -> {
                val prefix = if (definition.isMonitored) "${definition.className}Proxy" else "${definition.packageNamePrefix}${definition.className}"
                writer.writeDefinition(definition, prefix = prefix, isExternalDefinition = isExternal ?: false)
            }
        }
    }

}