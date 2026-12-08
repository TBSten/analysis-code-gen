/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/metadata/tag/TagResolver.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.port.koin.KoinCodeGenerator.Companion.LOGGER


internal class TagResolver {
    lateinit var resolver: KoinResolver
    private val tagExistenceCache = mutableMapOf<String, Boolean>()

    fun tagExists(app : KoinMetaData.Application) : Boolean {
        val tag = TagFactory.generateTag(app)
        return tagExistenceCache.getOrPut(tag) {
            resolveKoinDeclaration(tag) != null
        }
    }

    fun tagExists(module : KoinMetaData.Module) : Boolean {
        val tag = TagFactory.generateTag(module)
        return tagExistenceCache.getOrPut(tag) {
            resolveKoinDeclaration(tag) != null
        }
    }

    fun tagExists(def : KoinMetaData.Definition) : Boolean {
        val tag = TagFactory.generateTag(def)
        return tagExistenceCache.getOrPut(tag) {
            resolveKoinDeclaration(tag) != null
        }
    }

    fun tagPropertyExists(tag : String) : Boolean {
        return tagExistenceCache.getOrPut("prop:$tag") {
            resolveKoinPropertyDeclaration(tag) != null
        }
    }

    fun batchCheckTagsExist(modules: List<KoinMetaData.Module>, definitions: List<KoinMetaData.Definition>, applications: List<KoinMetaData.Application>) {
        val allTags = mutableSetOf<String>()
        
        modules.forEach { module ->
            allTags.add(TagFactory.generateTag(module))
        }
        
        definitions.forEach { def ->
            allTags.add(TagFactory.generateTag(def))
        }
        
        applications.forEach { app ->
            allTags.add(TagFactory.generateTag(app))
        }
        
        // Batch check all tags that aren't cached
        val uncachedTags = allTags.filter { it !in tagExistenceCache }
        uncachedTags.forEach { tag ->
            tagExistenceCache[tag] = resolveKoinDeclaration(tag) != null
        }
    }

    fun resolveKoinDeclaration(tag : String) : KoinResolvedDeclaration?{
        val name = TagFactory.prefixTag(tag, withGenPackage = true)
        val declaration = resolver.getClassDeclarationByName(name)
        return declaration
    }

//    // Compat with KSP1
//    //TODO change for property once KSP2
//    // getPropertyDeclarationByName(getKSNameFromString(name),true)
//    fun resolveKoinFunction(name : String) : Sequence<KoinFunction> {
//        return resolver.getFunctionDeclarationsByName(name,true)
//    }

    fun resolveKoinPropertyDeclaration(tag : String) : KoinResolvedDeclaration? {
        val name = TagFactory.prefixTag(tag, withGenPackage = true)
        val declaration = resolver.getPropertyDeclarationByName(name)
        return declaration
    }
}