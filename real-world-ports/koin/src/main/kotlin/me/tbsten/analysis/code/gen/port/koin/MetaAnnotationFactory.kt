/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/metadata/MetaAnnotationFactory.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.KoinMetaData.DependencyKind


internal object MetaAnnotationFactory {
    private val metaApplication = "MetaApplication"
    private val metaModule = "MetaModule"
    private val metaDefinition = "MetaDefinition"

    fun generate(application: KoinMetaData.Application): String {
        val fullpath = application.fullpath

        val includesTags = if (application.moduleIncludes?.isNotEmpty() == true) {
            application.moduleIncludes.joinToString("\",\"", prefix = "\"", postfix = "\"") { TagFactory.generateTag(it) }
        } else null

        val configurationsTag = if (application.configurations?.isNotEmpty() == true) {
            val configModules = application.configurations.flatMap { it.modules }
            if (configModules.isNotEmpty()) configModules.joinToString("\",\"", prefix = "\"", postfix = "\"") { TagFactory.generateTag(it) }
            else null
        } else null

        val includesString = includesTags?.let { ", includes=[$it]" } ?: ""
        val configurationsString = configurationsTag?.let { ", configurations=[$it]" } ?: ""

        return """
            @$metaApplication("$fullpath"$includesString$configurationsString)
        """.trimIndent()
    }

    fun generate(module: KoinMetaData.Module): String {
        val isObject = if (module.type.isObject) ", isObject = true" else ""
        val fullpath = module.fullpath
        val moduleId = module.hashId

        val includesTags = if (module.includes?.isNotEmpty() == true) {
            module.includes.joinToString("\",\"", prefix = "\"", postfix = "\"") { TagFactory.generateTag(it) }
        } else null

        val configurationsTag = if (module.configurationTags?.isNotEmpty() == true) {
            module.configurationTags.joinToString("\",\"", prefix = "\"", postfix = "\""){ it.name }
        } else null

        val includesString = includesTags?.let { ", includes=[$it]" } ?: ""
        val configurationsString = configurationsTag?.let { ", configurations=[$it]" } ?: ""

        return """
            @$metaModule("$fullpath",id="$moduleId"$includesString$configurationsString$isObject)
        """.trimIndent()
    }

    fun generate(def: KoinMetaData.Definition, module : KoinMetaData.Module): String {
        val fullpath = def.packageName + "." + def.label
        val dependencies = def.parameters.filterIsInstance<KoinMetaData.DefinitionParameter.Dependency>()

        val bindings = def.bindings.map { it.qualifiedName to it }.filter { (v,_) -> v !in fullWhiteList }.map { (v, t) -> TagFactory.generateTag( v,t) }
        val boundTypes = if (bindings.isNotEmpty()) bindings.joinToString(
            "\",\"",
            prefix = "\"",
            postfix = "\""
        ) else null

        val qualifier = def.qualifier

        val cleanedDependencies = dependencies
            .filter { !it.alreadyProvided && !it.hasDefault && !it.isNullable }
            .mapNotNull { dep ->
                if (dep.kind == DependencyKind.SingleValue) TagFactory.generateTag(dep)
                else {
                    val ksDeclaration = extractLazyOrListType(dep)
                    ksDeclaration?.let { TagFactory.generateTag(def, dep ,ksDeclaration) }
                }
            }

        val depsTags = if (cleanedDependencies.isNotEmpty()) cleanedDependencies.joinToString(
            "\",\"",
            prefix = "\"",
            postfix = "\""
        ) else null

        val depsString = depsTags?.let { ", dependencies=[$it]" } ?: ""

        val scopeDef = if (def.isScoped()) def.scope?.getValue() else null
        val scopeString = scopeDef?.let { ", scope=\"$it\"" } ?: ""
        val bindsString = boundTypes?.let { ", binds=[$it]" } ?: ""
        val qualifierString = qualifier?.let { ", qualifier=\"$it\"" } ?: ""

        val tagId = "${module.hashId}:${TagFactory.generateTag(module)}"

        return """
            @$metaDefinition("$fullpath",moduleTagId="$tagId"$depsString$scopeString$bindsString$qualifierString)
        """.trimIndent()
    }

    private fun extractLazyOrListType(it: KoinMetaData.DefinitionParameter.Dependency) =
        it.type.arguments.first().type?.declaration
}