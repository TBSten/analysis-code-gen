/*
 * Copyright 2017-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/ext/Utils.kt
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/ext/CodeGeneratorExt.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の Visibility を Native 用の値（KoinModel.kt）に置き換え、Visibility.toSourceString を internal にした。CodeGenerator.getNewFile は KoinOutput（KoinOutput.kt）のメンバにした
package me.tbsten.analysis.code.gen.port.koin

import java.io.OutputStream

/** `String.capitalize()`（上流が使う。Kotlin では非推奨なので同じ動きを自前で持つ）。 */
internal fun String.capitalizeFirst(): String =
    replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString() }

internal fun String.dotPackage() = if (isNotBlank()) "$this." else ""

internal fun OutputStream.appendText(str: String) {
    this.write(str.toByteArray())
}

internal fun Visibility.toSourceString() = when(this) {
    Visibility.PUBLIC -> "public "
    Visibility.INTERNAL -> "internal "
    Visibility.PRIVATE -> "private "
    Visibility.PROTECTED -> "protected "
    else -> ""
}