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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/FunctionComponentScanner.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.CodegenLogger

internal class FunctionComponentScanner(
    val logger: CodegenLogger,
    val onClassDefinitionFound: (KoinClass) -> Unit
) : FunctionScanner(isModuleFunction = false) {

    fun createFunctionDefinition(
        element: KoinAnnotated
    ): KoinMetaData.Definition? {
        val ksFunctionDeclaration = (element as KoinFunction)
        val packageName = ksFunctionDeclaration.packageName.filterForbiddenKeywords()
        val returnedType = ksFunctionDeclaration.returnType?.declaration?.simpleName?.toString()
        val qualifier = ksFunctionDeclaration.getQualifier()

        return returnedType?.let {
            val functionName = ksFunctionDeclaration.simpleName
            if (ksFunctionDeclaration.parent != null && functionName == "<init>"){
                // case of @Inject constructor()
                onClassDefinitionFound(ksFunctionDeclaration.parent!!)
                return null
            } else if (ksFunctionDeclaration.parent != null){
                logger.logging("parent is KClass ${ksFunctionDeclaration.parent} skipping as it should be in an inner class")
                return null
            }

            val annotations = element.getKoinAnnotations()
            val scopeAnnotation = annotations.getScopeAnnotation()

            val definition = if (scopeAnnotation != null){
                declareDefinition(scopeAnnotation.first, scopeAnnotation.second, packageName, qualifier, functionName, ksFunctionDeclaration, annotations)
            } else {
                annotations.firstNotNullOf { (annotationName, annotation) ->
                    declareDefinition(annotationName, annotation, packageName, qualifier, functionName, ksFunctionDeclaration, annotations)
                }
            }
            definition
        }
    }
}