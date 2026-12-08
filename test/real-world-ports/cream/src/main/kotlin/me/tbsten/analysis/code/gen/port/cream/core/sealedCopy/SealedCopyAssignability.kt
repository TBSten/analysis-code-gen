/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/sealedCopy/SealedCopyAssignability.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.core.sealedCopy

import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.KSTypeParameter

/**
 * Whether a delegate parameter of type [parameterType] can accept the value of an abstract
 * property of type [propertyType]. Shared by leaf classification ([classify]) and `@SealedCopy.Via`
 * validation ([collectSealedCopyViaErrors]) so both answer the question identically.
 */
internal fun isParameterAssignableFromProperty(
    propertyType: KSType,
    parameterType: KSType,
): Boolean {
    if (parameterType.isAssignableFrom(propertyType)) return true
    // Cover the generic case where both sides are unresolved type parameters
    // sharing the same name (e.g. Result<T> → Success<T>'s ctor takes T).
    val propDecl = propertyType.declaration
    val paramDecl = parameterType.declaration
    if (propDecl is KSTypeParameter && paramDecl is KSTypeParameter) {
        return propDecl.name.asString() == paramDecl.name.asString()
    }
    return false
}
