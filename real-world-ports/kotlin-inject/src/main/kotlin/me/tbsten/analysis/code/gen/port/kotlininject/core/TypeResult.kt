/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/TypeResult.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

import com.squareup.kotlinpoet.MemberName
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstAnnotation
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstFunction
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstType

/**
 * [TypeResult] wrapper that allows updating it's value.
 */
class TypeResultRef(val key: TypeKey, var result: TypeResult)

/**
 * Represents a certain type that can be constructed.
 */
sealed class TypeResult {

    open val children: Iterator<TypeResultRef> = EmptyIterator

    /**
     * A function or property declaration that provides a type.
     */
    class Provider(
        val name: String,
        val returnType: AstType,
        val isProperty: Boolean = false,
        val isPrivate: Boolean = false,
        val isOverride: Boolean = false,
        val isSuspend: Boolean = false,
        val result: TypeResultRef,
    ) : TypeResult() {
        override val children: Iterator<TypeResultRef>
            get() = iterator { yield(result) }
    }

    /**
     * Calls a function or property that can provide the type.
     */
    class Provides(
        val className: String,
        val methodName: String,
        val accessor: Accessor = Accessor.Empty,
        val receiver: TypeResultRef? = null,
        val isProperty: Boolean = false,
        val parameters: Map<String, TypeResultRef> = emptyMap(),
    ) : TypeResult() {
        override val children
            get() = iterator {
                receiver?.let { yield(it) }
                yieldAll(parameters.values)
            }
    }

    /**
     * The type is scoped to key.
     */
    class Scoped(
        val key: TypeKey,
        val accessor: Accessor,
        val result: TypeResultRef,
    ) : TypeResult() {
        override val children
            get() = iterator { yield(result) }
    }

    /**
     * A constructor for the type.
     */
    class Constructor(
        val type: AstType,
        val scope: AstAnnotation?,
        val outerClass: TypeResultRef?,
        val parameters: Map<String, TypeResultRef>,
        val supportsNamedArguments: Boolean,
    ) : TypeResult() {
        override val children
            get() = iterator {
                outerClass?.let { yield(it) }
                yieldAll(parameters.values)
            }
    }

    /**
     * A container that holds the type (ex: Set or Map).
     */
    class Container(
        val creator: String,
        val args: List<TypeResultRef>,
    ) : TypeResult() {
        override val children
            get() = args.iterator()
    }

    class AssistedFactory(
        val factoryType: AstType,
        val function: AstFunction,
        val result: TypeResultRef,
        val parameters: List<Pair<AstType, String>>,
    ) : TypeResult()

    class AssistedFunctionFactory(
        val factoryType: AstType,
        val function: AstFunction,
        val parameters: List<Pair<AstType, String>>,
        val injectFunction: AstFunction,
        val injectFunctionParameters: Map<String, TypeResultRef>
    ) : TypeResult()

    /**
     * A lambda function that returns the type.
     */
    class Function(
        val args: List<String>,
        val result: TypeResultRef,
    ) : TypeResult() {
        override val children
            get() = iterator { yield(result) }
    }

    /**
     * A named function that returns the type.
     */
    class NamedFunction(
        val name: MemberName,
        val args: List<String>,
        val parameters: Map<String, TypeResultRef>,
    ) : TypeResult() {
        override val children
            get() = parameters.values.iterator()
    }

    /**
     * An object type.
     */
    class Object(val type: AstType) : TypeResult()

    /**
     * An arg that represents the type. Used in provides & functions.
     */
    class Arg(val name: String) : TypeResult()

    /**
     * A local var in the current scope, used for [LateInit].
     */
    class LocalVar(val name: String) : TypeResult()

    /**
     * A lazy type.
     */
    class Lazy(val result: TypeResultRef) : TypeResult() {

        override val children
            get() = iterator { yield(result) }
    }

    /**
     * Construct a reference using lateinit, this allows cycles when using lazy/functions for construction.
     */
    class LateInit(val name: String, val result: TypeResultRef) : TypeResult() {
        override val children
            get() = iterator { yield(result) }
    }
}