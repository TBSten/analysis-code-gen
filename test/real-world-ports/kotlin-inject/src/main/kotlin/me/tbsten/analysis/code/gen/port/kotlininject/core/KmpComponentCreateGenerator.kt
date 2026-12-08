/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/KmpComponentCreateGenerator.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstClass
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstFunction
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstProvider

class KmpComponentCreateGenerator(
    private val provider: AstProvider,
    private val options: Options,
) {
    fun generate(
        componentClass: AstClass,
        kmpComponentCreateFunctions: List<AstFunction>,
    ) = with(provider) {
        FileSpec.builder(
            packageName = componentClass.packageName,
            fileName = "KmpComponentCreate${componentClass.name}",
        ).apply {
            kmpComponentCreateFunctions.forEach { kmpComponentCreateFunction ->
                addFunction(
                    FunSpec
                        .builder(kmpComponentCreateFunction.name)
                        .addOriginatingElement(kmpComponentCreateFunction)
                        .apply {
                            kmpComponentCreateFunction.annotations.forEach { annotation ->
                                addAnnotation(annotation.toAnnotationSpec())
                            }

                            addModifiers(
                                kmpComponentCreateFunction.visibility.toKModifier(),
                                KModifier.ACTUAL,
                            )

                            kmpComponentCreateFunction.receiverParameterType?.toTypeName()?.let(::receiver)

                            for (param in kmpComponentCreateFunction.parameters) {
                                addParameter(param.name, param.type.toTypeName())
                            }

                            val funcParams = kmpComponentCreateFunction.parameters.joinToString { "%N" }
                            val funcParamsNames = kmpComponentCreateFunction.parameters.map { it.name }.toTypedArray()

                            val returnTypeCompanion = when {
                                options.generateCompanionExtensions -> componentClass.companion?.type
                                else -> null
                            }

                            val returnTypeName = componentClass.type.toTypeName()

                            val (createReceiver, createReceiverClassName) = when (returnTypeCompanion) {
                                null -> "%T::class" to componentClass.toClassName()
                                else -> "%T" to returnTypeCompanion.toAstClass().toClassName()
                            }
                            addCode(
                                CodeBlock.of(
                                    "return $createReceiver.create($funcParams)",
                                    createReceiverClassName,
                                    *funcParamsNames
                                ),
                            )

                            returns(returnTypeName)
                        }.build(),
                )
            }
        }.build()
    }
}
