/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/options/CopyFunNamingStrategy.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.options

@Suppress("EnumEntryName", "RemoveRedundantBackticks")
internal enum class CopyFunNamingStrategy(
    val funName: (source: ClassDeclarationInfo, target: ClassDeclarationInfo) -> String,
) {
    `under-package`({ _, target ->
        target.fullName.replace(target.packageName + ".", "")
    }),
    `diff`(
        { source, target ->
            val sourceName = source.fullName
            val targetName = target.fullName
            var i = 0
            val minLength = minOf(sourceName.length, targetName.length)

            // 共通部分をスキップ
            while (i < minLength && sourceName[i] == targetName[i]) {
                i++
            }

            // second だけにある差分
            targetName.substring(i)
        },
    ),
    `simple-name`(
        { _, target -> target.simpleName },
    ),
    `full-name`(
        { _, target -> target.fullName },
    ),
    `inner-name`(
        { _, target ->
            target.underPackageName
                .split(".")
                .let {
                    if (it.size <= 1) {
                        it
                    } else {
                        it.subList(minOf(it.size, 1), it.size)
                    }
                }.joinToString(".")
        },
    ),
    ;

    companion object {
        val default: CopyFunNamingStrategy = `under-package`
    }
}

internal interface ClassDeclarationInfo {
    val packageName: String
    val underPackageName: String
    val simpleName: String

    val fullName: String
}
