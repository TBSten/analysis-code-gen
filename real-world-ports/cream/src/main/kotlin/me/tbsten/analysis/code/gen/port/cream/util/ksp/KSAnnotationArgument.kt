/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/util/ksp/KSAnnotationArgument.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の引数の読み取りをプロパティ参照から引数名の文字列に変更。
package me.tbsten.analysis.code.gen.port.cream.util.ksp

import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import kotlin.reflect.KClass
import kotlin.reflect.KProperty

/**
 * Read the value of the annotation argument called [name], cast to [T]. Returns `null` when the
 * argument is absent or its value is not a [T]. Replaces the repeated
 * `arguments.firstOrNull { it.name?.asString() == name }?.value as? T` boilerplate.
 *
 * Prefer the property-reference overloads over a string literal where a concrete annotation property
 * exists, so a rename of the property is caught by the compiler.
 */
internal inline fun <reified T> KSAnnotation.getArgument(name: String): T? =
    arguments
        .firstOrNull { it.name?.asString() == name }
        ?.value as? T

/**
 * Read the argument named by an annotation [property] whose declared type matches how KSP surfaces
 * the value (i.e. [String] / [Boolean] / numbers). The result type is inferred from the property, so
 * neither the name nor the type is spelled out, e.g. `getArgument<Boolean>("notCopyToObject")`.
 *
 * Note: a `KClass<*>` property has its own overload (KSP returns it as a [KSType]); arguments whose
 * KSP value type differs from the declared type in other ways (enums, nested annotations, arrays)
 * still need the string-named overload with the explicit value type.
 */
internal inline fun <reified T> KSAnnotation.getArgument(property: KProperty<T>): T? = getArgument<T>(property.name)

/**
 * Read a `KClass<*>` annotation argument named by [property]. KSP surfaces a class reference as a
 * [KSType], so this overload returns the [KSType] (no explicit type argument needed), e.g.
 * `getArgument<KSType>("source")`.
 */
@JvmName("getClassArgument")
internal fun KSAnnotation.getArgument(property: KProperty<KClass<*>>): KSType? = getArgument<KSType>(property.name)

/**
 * Read an `Array<*>` annotation argument named by [property]. KSP surfaces an array as a `List<*>`
 * (of `KSType` for `Array<KClass>`, of `KSAnnotation` for an array of nested annotations, …), so this
 * overload returns the `List<*>` (no explicit type argument needed), e.g.
 * `getArgument<List<*>>("sources")`.
 */
@JvmName("getArrayArgument")
internal fun KSAnnotation.getArgument(property: KProperty<Array<*>>): List<*>? = getArgument<List<*>>(property.name)
