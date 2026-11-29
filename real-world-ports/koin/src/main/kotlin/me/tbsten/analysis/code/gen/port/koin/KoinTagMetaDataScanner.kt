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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/KoinTagMetaDataScanner.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.CodegenLogger

private const val META_MODULE = "org.koin.meta.annotations.MetaModule"
private const val META_DEFINITION = "org.koin.meta.annotations.MetaDefinition"
private const val META_APPLICATION = "org.koin.meta.annotations.MetaApplication"

internal class KoinTagMetaDataScanner(
    private val logger: CodegenLogger,
) {
    internal lateinit var resolver: KoinResolver

    fun findInvalidSymbols(): List<KoinAnnotated> {
        val invalidSymbols = resolver.getSymbols(META_MODULE, isValid = false) + resolver.getSymbols(META_MODULE, isValid = false) + resolver.getSymbols(META_APPLICATION, isValid = false)
        if (invalidSymbols.isNotEmpty()) {
            logger.logging("Invalid definition symbols found.")
            logInvalidEntities(invalidSymbols)
            return invalidSymbols
        }

        return emptyList()
    }

    private fun logInvalidEntities(classDeclarationList: List<KoinAnnotated>) {
        classDeclarationList.forEach { logger.logging("Invalid entity: $it") }
    }

    fun findMetaModules(): List<KoinAnnotation> {
        return resolver.getAnnotationForSymbols(META_MODULE, isValid = true)
    }

    fun findMetaDefinitions(): List<KoinAnnotation> {
        return resolver.getAnnotationForSymbols(META_DEFINITION, isValid = true)
    }

    fun findMetaApplications(): List<KoinAnnotation> {
        return resolver.getAnnotationForSymbols(META_APPLICATION, isValid = true)
    }

    private fun KoinResolver.getSymbols(annotationName: String, isValid: Boolean): List<KoinAnnotated> {
        return this.getSymbolsWithAnnotation(annotationName)
            .filter { isValid == it.isValid }
            .toList()
    }

    private fun KoinResolver.getAnnotationForSymbols(annotationName: String, isValid: Boolean): List<KoinAnnotation> {
        return this.getSymbols(annotationName, isValid).map { it.annotations.first() }
    }
}
