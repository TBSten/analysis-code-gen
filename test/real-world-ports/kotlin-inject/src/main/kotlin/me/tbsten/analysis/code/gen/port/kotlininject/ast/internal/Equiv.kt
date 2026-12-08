/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:ast/core/src/main/kotlin/me/tatarka/kotlin/ast/internal/Equiv.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.ast.internal

fun <T> Iterable<T>.eqvItr(other: Iterable<T>, eqv: (T, T) -> Boolean): Boolean {
    val itr1 = iterator()
    val itr2 = other.iterator()
    while (itr1.hasNext()) {
        if (!itr2.hasNext()) {
            return false
        }
        val v1 = itr1.next()
        val v2 = itr2.next()
        if (!eqv(v1, v2)) {
            return false
        }
    }
    if (itr2.hasNext()) {
        return false
    }
    return true
}

fun <T : Any> T?.eqv(other: T?, eqv: (T, T) -> Boolean): Boolean =
    this == null && other == null ||
        this != null && other != null && eqv(this, other)

class HashCollector {
    var hash: Int = 1
        private set

    @Suppress("MagicNumber")
    fun hash(arg: Any?) {
        hash = 31 * hash + arg.hashCode()
    }
}

inline fun collectHash(collector: HashCollector = HashCollector(), block: HashCollector.() -> Unit): Int =
    collector.apply(block).hash
