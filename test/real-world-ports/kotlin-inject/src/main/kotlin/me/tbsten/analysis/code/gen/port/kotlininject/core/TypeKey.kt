/*
 * Copyright kotlin-inject contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、evant/kotlin-inject の LICENSE に基づき追記）
 */
// Ported-From: evant/kotlin-inject@5314482de3c7a12369daf8384a3a5a3894a72313:kotlin-inject-compiler/core/src/main/kotlin/me/tatarka/inject/compiler/TypeKey.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（me.tatarka.inject.compiler → port.kotlininject.core、me.tatarka.kotlin.ast → port.kotlininject.ast）。それ以外は上流のまま
package me.tbsten.analysis.code.gen.port.kotlininject.core

import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstAnnotation
import me.tbsten.analysis.code.gen.port.kotlininject.ast.AstType

class TypeKey(val type: AstType, val qualifier: AstAnnotation? = null) {

    override fun equals(other: Any?): Boolean {
        if (other !is TypeKey) return false
        return qualifier == other.qualifier && type == other.type
    }

    override fun hashCode(): Int {
        return collectHash {
            hash(type)
            hash(qualifier)
        }
    }

    override fun toString(): String = StringBuilder().apply {
        if (qualifier != null) {
            append(qualifier)
            append(" ")
        }
        append(type)
    }.toString()
}