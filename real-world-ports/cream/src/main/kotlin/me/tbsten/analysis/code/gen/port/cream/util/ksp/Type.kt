/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/util/ksp/Type.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。
package me.tbsten.analysis.code.gen.port.cream.util.ksp

import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.KSTypeParameter
import me.tbsten.analysis.code.gen.port.cream.ks.Variance

internal fun KSType.asString(
    omitPackages: List<String> = listOf("kotlin"),
    typeParameterToString: (KSType) -> String = { it.declaration.simpleName.asString() },
): String =
    buildString {
        val type = this@asString
        append(
            when (type.declaration) {
                is KSTypeParameter -> typeParameterToString(type)
                else ->
                    type.declaration
                        .let {
                            // remove package in omitPackages
                            if (it.packageName.asString() in omitPackages) {
                                it.qualifiedName!!
                                    .asString()
                                    .removePrefix("${it.packageName.asString()}.")
                            } else {
                                it.qualifiedName!!.asString()
                            }
                        }
            },
        )

        // type parameters
        if (arguments.isNotEmpty()) {
            append("<")

            append(
                arguments.joinToString(", ") { typeArg ->
                    // type variance
                    when (typeArg.variance) {
                        Variance.STAR -> "*"
                        Variance.INVARIANT,
                        Variance.COVARIANT,
                        Variance.CONTRAVARIANT,
                        -> {
                            if (typeArg.variance != Variance.INVARIANT) {
                                append(typeArg.variance.label)
                                append(" ")
                            }
                            typeArg.type!!.resolve().asString(
                                omitPackages = omitPackages,
                                typeParameterToString = typeParameterToString,
                            )
                        }
                    }
                },
            )
            append(">")
        }

        if (isMarkedNullable) append("?")
    }
