/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/CopyFunctionNameExt.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.common.resolveFunNameTemplate
import me.tbsten.analysis.code.gen.port.cream.options.ClassDeclarationInfo
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions
import me.tbsten.analysis.code.gen.port.cream.core.common.copyFunctionName as copyFunctionNameShared

internal fun KSClassDeclaration.toClassDeclarationInfo(): ClassDeclarationInfo {
    val kspClass = this
    return object : ClassDeclarationInfo {
        override val packageName: String = kspClass.packageName.asString()
        override val underPackageName: String = kspClass.underPackageName
        override val simpleName: String = kspClass.simpleName.asString()
        override val fullName: String = kspClass.fullName
    }
}

internal fun copyFunctionName(
    source: KSClassDeclaration,
    target: KSClassDeclaration,
    options: CreamOptions,
) = copyFunctionNameShared(
    source = source.toClassDeclarationInfo(),
    target = target.toClassDeclarationInfo(),
    options = options,
)

/**
 * Resolve [funNameTemplate] into the concrete name for the function generated from [source] to
 * [target]. cream intentionally does not validate the result's Kotlin-legality — an invalid name
 * (a keyword, illegal characters, …) simply fails to compile at the use site, and hard-coding
 * Kotlin's identifier rules here would only become a maintenance burden as they change.
 */
internal fun resolveFunName(
    funNameTemplate: String,
    source: KSClassDeclaration,
    target: KSClassDeclaration,
    options: CreamOptions,
): String =
    resolveFunNameTemplate(
        template = funNameTemplate,
        source = source.toClassDeclarationInfo(),
        target = target.toClassDeclarationInfo(),
        options = options,
    )

/**
 * Resolve the `funName` template for `@SealedCopy`. The target *is* the annotated [sealedClass],
 * and [me.tbsten.cream.DefaultCopyFunctionName] expands to `"copy"` (the sealed copy default)
 * rather than cream's `copyTo...` derived name.
 */
internal fun resolveSealedCopyFunName(
    funNameTemplate: String,
    sealedClass: KSClassDeclaration,
    options: CreamOptions,
): String {
    val info = sealedClass.toClassDeclarationInfo()
    return resolveFunNameTemplate(
        template = funNameTemplate,
        source = info,
        target = info,
        options = options,
        defaultName = "copy",
    )
}
