/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/CycleDetector.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstElement
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstProvider

/**
 * Builds of a stack of elements visited to see if we hit a cycle. Normally a cycle will cause a compile error. However
 * the cycle can be 'broken' by delaying construction.
 */
class CycleDetector {

    private val entries = mutableListOf<Entry>()
    private val resolving = mutableMapOf<TypeKey, String>()

    /**
     * Denote that construction is being delayed. A cycle that crosses a delayed element can be resolved.
     */
    fun delayedConstruction() {
        entries.add(Entry.Delayed)
    }

    /**
     * Returns the variable name if [CycleResult.Resolvable] was hit for the given type key lower in the tree. This
     * means you should create the variable that was referenced.
     */
    fun hitResolvable(key: TypeKey): String? {
        return resolving.remove(key)
    }

    /**
     * Checks that the given element with the given type will produce a cycle. The result is provided in the given block
     * so that then state can be rest after recursing.
     *
     * @see CycleResult
     */
    fun <T> check(key: TypeKey, element: AstElement, block: (CycleResult) -> T): T {
        val lastRepeatIndex = entries.indexOfLast { it is Entry.Element && it.value == element }
        val cycleResult = if (lastRepeatIndex != -1) {
            if (entries.indexOfLast { it is Entry.Delayed } > lastRepeatIndex) {
                val name = key.type.toVariableName()
                resolving[key] = name
                CycleResult.Resolvable(name)
            } else {
                CycleResult.Cycle
            }
        } else {
            entries.add(Entry.Element(element))
            CycleResult.None
        }
        val result = block(cycleResult)
        // Pop back up, removing any Delayed entries as well.
        if (cycleResult == CycleResult.None) {
            while (entries.removeLastOrNull() is Entry.Delayed) {
                // ignore
            }
        }
        return result
    }

    /**
     * Produce a trace of visited elements.
     */
    fun trace(provider: AstProvider): String = entries.mapNotNull {
        // filter only elements with a source.
        when (it) {
            is Entry.Element -> it.value
            else -> null
        }
    }.reversed().joinToString(separator = "\n") { with(provider) { it.toTrace() } }

    private sealed class Entry {
        class Element(val value: AstElement) : Entry()
        data object Delayed : Entry()
    }
}

sealed class CycleResult {
    /**
     * There was no cycle, you may proceed normally.
     */
    data object None : CycleResult()

    /**
     * There was a cycle, you should error out.
     */
    data object Cycle : CycleResult()

    /**
     * There was a cycle but it was across a delayed construction so it can be resolved. Reference the variable here
     * with the given name and call [CycleDetector.hitResolvable] higher up the tree to create it.
     */
    class Resolvable(val name: String) : CycleResult()
}