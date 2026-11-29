/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/DeclarationName.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 `KClass` の引数を `CreamAnnotation` に変更。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.error.UnknownCreamException
import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation

internal val KSDeclaration.fullName: String
    get() =
        qualifiedName?.asString()
            ?: throw UnknownCreamException("qualifiedName is null")

internal val KSDeclaration.underPackageName: String
    get() = fullName.replace("${packageName.asString()}.", "")

internal val CreamAnnotation.fullName: String
    get() =
        qualifiedName
            ?: throw UnknownCreamException("qualifiedName is null")
