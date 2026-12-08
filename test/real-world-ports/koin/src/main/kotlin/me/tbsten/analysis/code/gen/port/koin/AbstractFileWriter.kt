/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/AbstractFileWriter.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import java.io.OutputStream

internal abstract class AbstractFileWriter(val codeGenerator: KoinOutput) {

    abstract val fileName: String
    protected fun createFileStream(): OutputStream = codeGenerator.getNewFile(fileName = fileName)
    protected var fileStream: OutputStream? = null
    protected fun write(string: String) { fileStream?.appendText(string) }
    protected fun writeln(line: String) = write("$line\n")
    protected fun writeEmptyLine() = writeln("")

    protected fun generateIncludes(modules : List<KoinMetaData.ModuleInclude>): String {
        return modules.joinToString(separator = ",\n\t\t") {
            val ctor = if (!it.isObject) "()" else ""
            if (it.packageName.isEmpty()) "${it.className}$ctor.module"
            else "${it.packageName}.${it.className}$ctor.module"
        }
    }
}