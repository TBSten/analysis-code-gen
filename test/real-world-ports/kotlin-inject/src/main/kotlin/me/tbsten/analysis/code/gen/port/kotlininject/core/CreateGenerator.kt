/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/CreateGenerator.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.plusParameter
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstClass
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstConstructor
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstParam
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstProvider
import kotlin.reflect.KClass

class CreateGenerator(private val astProvider: AstProvider, private val options: Options) {

    fun create(
        element: AstClass,
        constructor: AstConstructor?,
        injectComponent: TypeSpec,
        optIn: AnnotationSpec?,
    ): List<FunSpec> {
        @Suppress("MaxLineLength")
        val companion = if (options.generateCompanionExtensions) {
            element.companion.also {
                if (it == null) {
                    astProvider.error(
                        """Missing companion for class: ${element.toClassName()}.
                            |When you have the option me.tatarka.inject.generateCompanionExtensions=true you must declare a companion option on the component class for the extension function to apply to.
                            |You can do so by adding 'companion object' to the class.
                        """.trimMargin(),
                        element
                    )
                }
            }
        } else {
            null
        }
        return mutableListOf<FunSpec>().apply {
            val typeName = element.type.toTypeName()
            val params = constructor?.parameters ?: emptyList()
            add(generateCreate(element, typeName, constructor, injectComponent, companion, params, optIn))
            val nonDefaultParams = constructor?.parameters?.filter { !it.hasDefault } ?: emptyList()
            if (params.size != nonDefaultParams.size) {
                add(generateCreate(element, typeName, constructor, injectComponent, companion, nonDefaultParams, optIn))
            }
        }
    }

    private fun generateCreate(
        element: AstClass,
        typeName: TypeName,
        constructor: AstConstructor?,
        injectComponent: TypeSpec,
        companion: AstClass?,
        params: List<AstParam>,
        optIn: AnnotationSpec?,
    ): FunSpec {
        return FunSpec.builder("create")
            .apply {
                if (optIn != null) {
                    addAnnotation(optIn)
                }
                addModifiers(element.visibility.toKModifier())
                if (constructor != null) {
                    for (param in params) {
                        addParameter(param.toParameterSpec())
                    }
                }
                if (companion != null) {
                    receiver(companion.type.toTypeName())
                } else {
                    receiver(KClass::class.asClassName().plusParameter(typeName))
                }
            }
            .returns(typeName)
            .apply {
                val codeBlock = CodeBlock.builder()
                codeBlock.add("return %N(", injectComponent)
                if (constructor != null) {
                    params.forEachIndexed { i, parameter ->
                        if (i != 0) {
                            codeBlock.add(", ")
                        }
                        codeBlock.add("%N", parameter.name)
                    }
                }
                codeBlock.add(")")
                addCode(codeBlock.build())
            }
            .build()
    }
}
