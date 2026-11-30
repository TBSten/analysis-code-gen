/*
 * Copyright (C) 2018 Square, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Ported-From: square/moshi@7f957b18ea123b7bb2ffc9d3c079e680eecf15e1:moshi-kotlin-codegen/src/main/java/com/squareup/moshi/kotlin/codegen/api/TargetConstructor.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。
package me.tbsten.analysis.code.gen.port.moshi.api

import com.squareup.kotlinpoet.KModifier

/** A constructor in user code that should be called by generated code. */
@InternalMoshiCodegenApi
public data class TargetConstructor(
  val parameters: LinkedHashMap<String, TargetParameter>,
  val visibility: KModifier,
  val signature: String?
) {
  init {
    visibility.checkIsVisibility()
  }
}
