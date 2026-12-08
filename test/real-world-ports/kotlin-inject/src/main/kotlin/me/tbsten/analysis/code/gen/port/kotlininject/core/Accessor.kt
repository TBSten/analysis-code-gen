/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/Accessor.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

fun Accessor(vararg components: String): Accessor = Accessor(components.toList())

data class Accessor(val components: List<String>) {
    override fun toString(): String = components.joinToString(".")

    companion object {
        val Empty = Accessor(emptyList())
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun isNotEmpty() = components.isNotEmpty()

    inline val size: Int
        get() = components.size

    operator fun plus(part: String): Accessor {
        return Accessor(components + part)
    }

    /**
     * Resolves the given accessor in the scope of this accessor.
     * ex:
     * ```
     * "".resolve("a.b") -> "a.b"
     * "a".resolve("a.b") -> "b"
     * "a".resolve("a.b.c") -> "b.c"
     * "a.b".resolve("a.b.c") -> "c"
     * "a".resolve("b.c") -> "b.c"
     * "a.b.c".resolve("a.b") -> "a.b"
     * ```
     */
    fun resolve(accessor: Accessor): Accessor {
        if (accessor.size < size) {
            return accessor
        }
        for (i in components.indices) {
            if (i >= accessor.size) {
                return accessor
            }
            if (components[i] != accessor.components[i]) {
                return accessor.sublist(i)
            }
        }
        return accessor.sublist(size)
    }

    private fun sublist(startIndex: Int): Accessor {
        return if (startIndex == 0) {
            this
        } else {
            Accessor(components.subList(startIndex, size))
        }
    }
}

@Suppress("NOTHING_TO_INLINE")
inline fun Accessor?.orEmpty(): Accessor = this ?: Accessor.Empty