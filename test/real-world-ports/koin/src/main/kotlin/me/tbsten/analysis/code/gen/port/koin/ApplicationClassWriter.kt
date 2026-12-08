/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/ApplicationClassWriter.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin


internal class ApplicationClassWriter(
    codeGenerator: KoinOutput,
    val application: KoinMetaData.Application,
) : AbstractFileWriter(codeGenerator) {

    override val fileName : String = generateApplicationFileName(application)
    private fun generateApplicationFileName(m: KoinMetaData.Application): String {
        val extensionName = m.packageName("$")
        return "${m.name}Gen${extensionName}"
    }

    val extensionBase = application.packageName+"."+application.name
    val visibility = application.visibility.toSourceString()

    fun writeApplication() {
        fileStream = createFileStream()
        writeImports()
        writeConfigurationMap()
        writeKoinConfigurationField()
        writeStartKoinFunction()
        writeKoinApplicationFunction()
    }

    private fun writeImports() {
        writeln(APP_HEADER)
        writeEmptyLine()
    }

    private fun writeConfigurationMap() {
        val configurationListString = application.configurations?.flatMap { configuration -> configuration.modules }?.distinct()?.let { generateIncludes(it.sortedBy { it.packageName+"."+it.className }) }
        writeln("$visibility val $extensionBase.configurationModules : List<Module> get() = listOf($configurationListString)")
    }

    private fun writeKoinConfigurationField() {
        val moduleIncludes = application.moduleIncludes?.let { "+ listOf(${generateIncludes(it.sortedBy { it.packageName+"."+it.className })})" } ?: ""
        val configString = """
            $visibility fun $extensionBase.koinConfiguration(config : KoinAppDeclaration?=null) : KoinAppDeclaration = {
                includes(config)
                modules(configurationModules$moduleIncludes)
            }
        """.trimIndent()

        writeln(configString)
    }

    private fun writeStartKoinFunction() {
        writeln("""
            @KoinApplicationDslMarker
            $visibility fun $extensionBase.startKoin(config : KoinAppDeclaration?=null) : KoinApplication {
                return KoinPlatformTools.defaultContext().startKoin(koinConfiguration(config))
            }
        """.trimIndent())
    }

    private fun writeKoinApplicationFunction() {
        writeln("""
            @KoinApplicationDslMarker
            $visibility fun $extensionBase.koinApplication(config : KoinAppDeclaration?=null) : KoinApplication {
                return org.koin.dsl.koinApplication(koinConfiguration(config))
            }
        """.trimIndent())
    }

}