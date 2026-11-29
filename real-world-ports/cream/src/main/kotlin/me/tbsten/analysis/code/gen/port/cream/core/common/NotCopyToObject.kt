/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/common/NotCopyToObject.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の引数の読み取りをプロパティ参照から引数名の文字列に変更。
package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyToChildren
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument

/**
 * Read the `@CopyToChildren.notCopyToObject` boolean. Returns `null` when the argument is absent (so
 * callers can fall back to the `cream.notCopyToObject` option). KSP2's AA backend omits arguments
 * left at their default from [KSAnnotation.arguments], which is exactly the "unset" case.
 */
internal fun KSAnnotation.notCopyToObject(): Boolean? = getArgument<Boolean>("notCopyToObject")
