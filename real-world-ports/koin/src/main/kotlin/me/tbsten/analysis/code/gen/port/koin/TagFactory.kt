/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/metadata/tag/TagFactory.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin


internal object TagFactory {
    private const val KOIN_TAG_SEPARATOR = "_"
    private const val QUALIFIER_SYMBOL = "Q_"
    private const val SCOPE_SYMBOL = "S_"
    private const val TAG_PREFIX = "_KSP_"

    fun generateTag(app: KoinMetaData.Application): String {
        return with(app) {
            listOfNotNull(
                packageName.clearPackageSymbols()+"." + name,
            ).joinToString(separator = KOIN_TAG_SEPARATOR)
        }.camelCase()
    }

    fun generateTag(module: KoinMetaData.Module): String {
        return with(module) {
            listOfNotNull(
                packageName.clearPackageSymbols()+"." + name,
                if (isExpect) "Expect" else null,
                if (isActual) "Actual" else null
            ).joinToString(separator = KOIN_TAG_SEPARATOR)
        }.camelCase()
    }

    fun generateTag(module: KoinMetaData.ModuleInclude): String {
        return with(module) {
            listOfNotNull(
                packageName.clearPackageSymbols() + "." +className.capitalizeFirst(),
                if (isExpect) "Expect" else null,
                if (isActual) "Actual" else null
            ).joinToString(separator = KOIN_TAG_SEPARATOR)
        }
    }

    fun generateTag(definition: KoinMetaData.Definition, clazz: KoinDeclaration): String {
        return with(definition) {
            listOfNotNull(
                clazz.qualifiedName ?: "",
                qualifier?.let { "$QUALIFIER_SYMBOL${escapeTagClass(it)}" },
                scope?.getTagValue()?.camelCase()?.let { "$SCOPE_SYMBOL$it" },
                if (isExpect) "Expect" else null,
                if (isActual) "Actual" else null
            ).joinToString(separator = KOIN_TAG_SEPARATOR).camelCase()
        }
    }

    fun generateTag(definition: KoinMetaData.Definition, dep: KoinMetaData.DefinitionParameter.Dependency, clazz: KoinDeclaration): String {
        return with(definition) {
            listOfNotNull(
                clazz.qualifiedName ?: "",
                qualifier?.let { "$QUALIFIER_SYMBOL${escapeTagClass(it)}" },
                scope?.getTagValue()?.camelCase()?.let { "$SCOPE_SYMBOL$it" },
                if (isExpect) "Expect" else null,
                if (isActual) "Actual" else null
            ).joinToString(prefix = "${dep.name}:", separator = KOIN_TAG_SEPARATOR)
        }
    }

    fun generateTag(name : String?, binding: KoinDeclaration): String {
        return listOfNotNull(
            name,
            if (binding.isExpect) "Expect" else null,
            if (binding.isActual) "Actual" else null
        ).joinToString(separator = KOIN_TAG_SEPARATOR)
    }

    fun generateTag(scope : KoinMetaData.Scope.ClassScope) : String{
        return scope.type.qualifiedNameCamelCase() ?: ""
    }

    fun generateTag(definition: KoinMetaData.Definition): String {
        return with(definition) {
            listOfNotNull(
                packageName.camelCase().clearPackageSymbols() + label.capitalizeFirst(),
                qualifier?.let { "$QUALIFIER_SYMBOL${escapeTagClass(it)}" },
                scope?.getTagValue()?.camelCase()?.let { "$SCOPE_SYMBOL$it" },
                if (isExpect) "Expect" else null,
                if (isActual) "Actual" else null
            ).joinToString(separator = KOIN_TAG_SEPARATOR)
        }
    }

    fun generateTag(dep: KoinMetaData.DefinitionParameter.Dependency): String {
        return with(dep) {
            val ksDeclaration = dep.type.declaration
            val fullClassName = ksDeclaration.qualifiedName
            val isExpect = ksDeclaration.isExpect
            val isActual = ksDeclaration.isActual

            listOfNotNull(
                fullClassName,
                qualifier?.let { "$QUALIFIER_SYMBOL${escapeTagClass(it)}" },
                if (isExpect) "Expect" else null,
                if (isActual) "Actual" else null
            ).joinToString(prefix = "${dep.name}:", separator = KOIN_TAG_SEPARATOR)
        }
    }

    fun createTagForScope(classTag: String, def: MetaDefinitionData) = "$classTag$KOIN_TAG_SEPARATOR$SCOPE_SYMBOL${def.scope}"
    fun createTagForQualifier(classTag: String, def: MetaDefinitionData) = "$classTag$KOIN_TAG_SEPARATOR$QUALIFIER_SYMBOL${def.qualifier}"
    fun prefixTag(classTag: String, withGenPackage : Boolean) = if (withGenPackage) "${GenerationConfig.getGenerationPath()}.$TAG_PREFIX$classTag" else "$TAG_PREFIX$classTag"

    private fun escapeTagClass(qualifier : String) : String {
        val cleanedQualifier = if (qualifier.contains("\\$")) qualifier.replace("\\$", "") else qualifier
        val value = if (!cleanedQualifier.contains(".")) qualifier
        else {
            cleanedQualifier.split(".").joinToString("") { it.capitalizeFirst() }
        }
        return value
    }
}