/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/Visibility.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 enum の引数の値（`KSEnumEntryValue`）の読み取りを追加。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.getVisibility
import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.Visibility
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyVisibility
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument

internal val KSClassDeclaration.visibilityStr: String
    get() =
        when (getVisibility()) {
            Visibility.PUBLIC -> "public"
            Visibility.PRIVATE -> "private"
            Visibility.PROTECTED -> "protected"
            Visibility.INTERNAL -> "internal"
            Visibility.LOCAL,
            Visibility.JAVA_PACKAGE,
            -> ""
        }

/**
 * Resolve the visibility modifier to emit for a generated copy function.
 *
 * This is the single source of truth for the [CopyVisibility] -> Kotlin modifier mapping.
 *
 * Precedence: an explicit annotation `visibility` wins. When the annotation leaves it at
 * [CopyVisibility.INHERIT] (unspecified), the project-level `cream.defaultVisibility` option
 * ([CreamOptions.defaultVisibility]) is applied. When that is *also* [CopyVisibility.INHERIT]
 * (the default), the modifier falls back to [inheritFrom]'s own visibility, preserving cream's
 * behaviour from before either knob existed.
 */
context(options: CreamOptions)
internal fun CopyVisibility.toModifierString(inheritFrom: KSClassDeclaration): String {
    val effective = if (this == CopyVisibility.INHERIT) options.defaultVisibility else this
    return when (effective) {
        CopyVisibility.INHERIT -> inheritFrom.visibilityStr
        CopyVisibility.PUBLIC -> "public"
        CopyVisibility.INTERNAL -> "internal"
    }
}

/**
 * Read a [CopyVisibility] from a `visibility` annotation argument. KSP surfaces enum
 * arguments as a [KSType] / [KSClassDeclaration] (or, defensively, an [Enum] / [String]).
 * Falls back to [CopyVisibility.INHERIT] when the argument is absent or unrecognised, so
 * omitting `visibility` keeps the prior behaviour.
 */
internal fun KSAnnotation.copyVisibilityArgument(name: String = "visibility"): CopyVisibility {
    val value = getArgument<Any>(name) ?: return CopyVisibility.INHERIT
    val entryName =
        when (value) {
            is me.tbsten.analysis.code.gen.port.cream.ks.KSEnumEntryValue -> value.simpleName
            is KSClassDeclaration -> value.simpleName.asString()
            is KSType -> value.declaration.simpleName.asString()
            is Enum<*> -> value.name
            is String -> value
            else -> return CopyVisibility.INHERIT
        }
    return runCatching { CopyVisibility.valueOf(entryName) }.getOrDefault(CopyVisibility.INHERIT)
}
