/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/Context.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

import com.squareup.kotlinpoet.NameAllocator
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstClass
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstProvider
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstType

/**
 * A context to find types in. Holds enough info to figure out how to obtain the type.
 */
data class Context(
    val provider: AstProvider,
    val className: String,
    val types: TypeCollector.Result,
    val scopeComponent: AstClass?,
    val scopeInterface: AstClass?,
    val nameAllocator: NameAllocator,
    val args: List<Pair<AstType, String>> = emptyList(),
    val skipScoped: TypeKey? = null,
    val skipProvider: AstType? = null,
) {
    fun withoutScoped(scoped: TypeKey, scopeComponent: AstClass) =
        copy(skipScoped = scoped, scopeComponent = scopeComponent)

    fun withoutProvider(provider: AstType) = copy(skipProvider = provider)

    fun withArgs(args: List<Pair<AstType, String>>) = copy(args = args)

    fun withoutArgs() = copy(args = emptyList())

    fun withTypes(types: TypeCollector.Result) = if (this.types === types) {
        this
    } else {
        copy(types = types)
    }

    fun copyNameAllocator() = copy(nameAllocator = nameAllocator.copy())
}