/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/util/Sequence.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.util

internal fun <T> Sequence<T>.isCountMoreThan(
    count: Int,
    include: Boolean,
): Boolean {
    if (count < 0) return true // 負の数よりは常に多い
    val threshold = if (include) count else count + 1
    var currentCount = 0
    for (e in this) {
        currentCount++
        if (currentCount >= threshold) return true
    }
    return false
}

internal fun <T> Sequence<T>.isCountLessThan(
    count: Int,
    include: Boolean,
): Boolean {
    if (count < 0) return false // 負の数より少なくなることはない
    val threshold = if (include) count else count - 1
    if (threshold < 0) return false // 0未満の閾値より少なくなることはない (空のシーケンスの場合を除くが、その場合は currentCount < 0 となるので問題ない)
    var currentCount = 0
    for (e in this) {
        currentCount++
        if (currentCount > threshold) return false
    }
    return true
}
