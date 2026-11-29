/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/GenerationConfig.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.KoinCodeGenerator.Companion.LOGGER


internal object GenerationConfig {

    private const val DEFAULT_GEN_PACKAGE = "org.koin.ksp.generated"
    // ⭐️ スレッドごとに持つ（上流は object の var。並行して動く別ビルドの値が混ざらないようにする）
    private val generationPath = ThreadLocal.withInitial { DEFAULT_GEN_PACKAGE }

    /** 上流は一度設定した値が残る。ここでは各ラウンドの最初に既定へ戻してから設定する。 */
    fun reset() = generationPath.set(DEFAULT_GEN_PACKAGE)

    fun setGenerationPath(path : String?){
        if (path != null){
            if (isValidKotlinPackageName(path)){
                generationPath.set(path)
                LOGGER.warn("Koin generation path: '${generationPath.get()}'")
            } else {
                throw IllegalArgumentException("Invalid Kotlin package name: '$path'")
            }
        }
    }

    private fun isValidKotlinPackageName(packageName: String): Boolean {
        if (packageName.isEmpty()) return false
        
        val segments = packageName.split('.')
        return segments.all { segment ->
            segment.isNotEmpty() && 
            isValidKotlinIdentifier(segment) &&
            !isKotlinKeyword(segment)
        }
    }

    fun isValidKotlinIdentifier(identifier: String): Boolean {
        if (identifier.isEmpty()) return false
        
        val first = identifier.first()
        if (!first.isLetter() && first != '_') return false
        
        return identifier.all { it.isLetterOrDigit() || it == '_' }
    }

    fun isKotlinKeyword(word: String): Boolean {
        val keywords = setOf(
            // Hard keywords
            "as", "break", "class", "continue", "do", "else", "false", "for",
            "fun", "if", "in", "interface", "is", "null", "object", "package",
            "return", "super", "this", "throw", "true", "try", "typealias",
            "typeof", "val", "var", "when", "while",
            // Soft keywords that should be avoided in package names
            "by", "catch", "constructor", "delegate", "dynamic", "field", "file",
            "finally", "get", "import", "init", "param", "property", "receiver",
            "set", "setparam", "where"
        )
        return word in keywords
    }

    fun getGenerationPath(): String = generationPath.get()
}