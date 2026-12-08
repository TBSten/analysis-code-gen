/*
 * Copyright 2017-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/scanner/KoinMetaDataScanner.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.CodegenLogger

internal class KoinMetaDataScanner(
    private val logger: CodegenLogger
) {

    private val applicationMetadataScanner = ApplicationScanner(logger)
    private val moduleMetadataScanner = ModuleScanner(logger)
    private val componentMetadataScanner = ClassComponentScanner(logger)
    private val functionMetadataScanner = FunctionComponentScanner(logger){ classFound ->
        val def = componentMetadataScanner.createClassDefinition(classFound)
        addToModule(def, defaultModule, currentIndex)
    }
    
    // Cache for module lookup optimization
    private var moduleCache: Map<String, KoinMetaData.Module> = emptyMap()
    private lateinit var currentIndex: List<KoinMetaData.Module>
    private lateinit var defaultModule: KoinMetaData.Module

    fun findInvalidSymbols(resolver: KoinResolver): List<KoinAnnotated> {
        val invalidModuleSymbols = resolver.getInvalidSymbols("org.koin.core.annotation.Module")
        val invalidDefinitionSymbols = resolver.getInvalidDefinitionSymbols()

        val invalidSymbols = invalidModuleSymbols + invalidDefinitionSymbols
        if (invalidSymbols.isNotEmpty()) {
            logger.logging("Invalid definition symbols found.")
            logInvalidEntities(invalidSymbols)
            return invalidSymbols
        }

        return emptyList()
    }

    fun scanApplicationsAndConfigurations(
        resolver: KoinResolver,
        moduleList: List<KoinMetaData.Module>,
    ): List<KoinMetaData.Application> {
        val applications = scanClassApplications(resolver)
        return if (applications.isNotEmpty()){

            val activeConfigurations = applications.flatMap { it.configurationTags }.toSet()
            val configurations = extractAndBuildConfigurations(activeConfigurations, moduleList, resolver)

            // add configs content
            applications.map { application ->
                val configKeys = application.configurationTags
                application.copy(
                    configurations = configKeys.map { config -> configurations.first { it.name == config.name } }
                )
            }
        } else emptyList()
    }

    private fun extractAndBuildConfigurations(
        runningConfigurations: Set<KoinMetaData.ConfigurationTag>,
        moduleList: List<KoinMetaData.Module>,
        resolver: KoinResolver
    ): List<KoinMetaData.Configuration> {
        val localConfigurations = runningConfigurations.associateWith { config -> // Module to see any @Config
            moduleList.filter { if (it.configurationTags?.isNotEmpty() == true) config in it.configurationTags else false }
        }.toMutableMap()

        //check in meta modules
        val metaConfigurations = extractMetaModulesInConfigurations(resolver)

        // now associate all configs
        associateConfigurations(metaConfigurations, localConfigurations)

        return localConfigurations.mapToConfiguration()
    }

    private fun MutableMap<KoinMetaData.ConfigurationTag, List<KoinMetaData.Module>>.mapToConfiguration() : List<KoinMetaData.Configuration> {
        return map { (k,v) ->
            KoinMetaData.Configuration(
                k.name,v.map { KoinMetaData.ModuleInclude(packageName = it.packageName, className = it.name, isExpect = false, isActual = false, isObject = it.type.isObject) }
            )
        }
    }

    fun extractMetaModulesInConfigurations(resolver: KoinResolver): Map<String, List<MetaModuleData>> {
        val metaModulesWithConfig = extractMetaModulesForConfig(resolver)

        val allMetaConfigs = metaModulesWithConfig.flatMap { it.configList }.distinct()
        val metaConfigurations = allMetaConfigs.associateWith { config ->
            metaModulesWithConfig.mapNotNull { if (config in it.configList) it else null }
        }
        return metaConfigurations
    }

    private fun associateConfigurations(
        metaConfigurations: Map<String, List<MetaModuleData>>,
        configurations: MutableMap<KoinMetaData.ConfigurationTag, List<KoinMetaData.Module>>
    ) {
        metaConfigurations.forEach { (configName, modulesName) ->
            val foundConfig = configurations[KoinMetaData.ConfigurationTag(configName)]
            if (foundConfig == null){
                logger.info("skip configuration '$configName' with $modulesName")
            }
            foundConfig?.let {
                val newList = modulesName.toSet().map { module ->
                    val moduleName = module.value
                    val lastDotIndex = moduleName.lastIndexOf('.')
                    val (packageName, moduleNameOnly) = if (lastDotIndex >= 0) {
                        moduleName.substring(0, lastDotIndex) to moduleName.substring(lastDotIndex + 1)
                    } else {
                        "" to moduleName
                    }
                    KoinMetaData.Module(packageName, moduleNameOnly, type = if(module.isObject) KoinMetaData.ModuleType.OBJECT else KoinMetaData.ModuleType.CLASS)
                }
                configurations[KoinMetaData.ConfigurationTag(configName)] = foundConfig + newList
            }
        }
    }

    data class MetaModuleData(val value : String, val configList : List<String>, val isObject : Boolean)

    // return Module <-> List<Config>
    private fun extractMetaModulesForConfig(resolver: KoinResolver): List<MetaModuleData> =
        resolver.getExternalMetaModulesSymbols()
            .mapNotNull { metaModule ->
                val annotation = metaModule.annotations.firstOrNull { it.shortName == "MetaModule" }

                val value = annotation?.arguments?.getValueArgument()
                value?.let {
                    val configList = annotation.arguments.firstOrNull { it.name == "configurations" }?.value as? ArrayList<String>
                            ?: emptyList()
                    val isObject = annotation.arguments.firstOrNull { it.name == "isObject" }?.value as? Boolean ?: false

                    // keep only modules with config
                    if (configList.isNotEmpty()) {
                        MetaModuleData(
                            value,
                            configList,
                            isObject
                        )
                    } else null
                }
        }

    fun scanKoinModulesAndDefinitions(
        defaultModule: KoinMetaData.Module,
        resolver: KoinResolver
    ): List<KoinMetaData.Module> {
        val moduleList = scanClassModules(resolver)
        currentIndex = moduleList.generateScanComponentIndex()
        this.defaultModule = defaultModule
        
        // Build module lookup cache to optimize addToModule performance
        moduleCache = buildModuleLookupCache(currentIndex)
        
        scanClassComponents(resolver)
        scanFunctionComponents(resolver)
        scanDefaultProperties(currentIndex+defaultModule, resolver)
        scanExternalDefinitions(resolver)
        return moduleList
    }

    private fun scanDefaultProperties(
        index: List<KoinMetaData.Module>,
        resolver: KoinResolver
    ) {
        val propertyValues: List<KoinMetaData.PropertyValue> = resolver.getValidSymbols("org.koin.core.annotation.PropertyValue")
            .mapNotNull { def ->
            def.annotations
                .first { it.shortName == "PropertyValue" }
                .let { a ->
                    val id = a.arguments.first().value?.toString()
                    val field = (a.parent as? KoinDeclaration)
                    id?.let { field?.qualifiedName?.let { KoinMetaData.PropertyValue(id = id ,  it) } }
                }
        }

        val allProperties = index
            .flatMap { it.definitions }
            .flatMap { it.parameters }
            .filterIsInstance<KoinMetaData.DefinitionParameter.Property>()

        //associate default values - optimized O(n) lookup instead of O(n*m)
        val propertyMap = allProperties.groupBy { it.value }
        propertyValues.forEach { propertyValue ->
            propertyMap[propertyValue.id]?.forEach { property ->
                property.defaultValue = propertyValue
            }
        }
    }

    private fun scanExternalDefinitions(
        resolver: KoinResolver
    ) {
        resolver.getExternalDefinitionSymbols()
            .filter { !it.isExpect }
            .mapNotNull { definitionDeclaration ->
                definitionDeclaration.annotations
                    .first { it.shortName == DEFINITION_ANNOTATION }.arguments.first().value?.toString()
                    ?.let { packageValue ->
                        KoinMetaData.ExternalDefinition(targetPackage = packageValue, name = definitionDeclaration.simpleName)
                    }
            }
            .forEach { extDef ->
                val module = findModuleForDefinition(extDef.targetPackage, currentIndex, null)
                module?.externalDefinitions?.add(extDef)
            }
    }

    private fun scanClassApplications(resolver: KoinResolver): List<KoinMetaData.Application> {
        logger.logging("scan applications ...")
        return resolver.getValidSymbols("org.koin.core.annotation.KoinApplication")
            .filterIsInstance<KoinClass>()
            .map { applicationMetadataScanner.createClassApplication(it) }
            .toList()
    }

    private fun scanClassModules(resolver: KoinResolver): List<KoinMetaData.Module> {
        logger.logging("scan modules ...")
        return resolver.getValidSymbols("org.koin.core.annotation.Module")
            .filterIsInstance<KoinClass>()
            .map { moduleMetadataScanner.createClassModule(it) }
            .toList()
    }

    private fun List<KoinMetaData.Module>.generateScanComponentIndex(): List<KoinMetaData.Module> {
        val moduleList = hashMapOf<String, KoinMetaData.Module>()
        val emptyScanList = arrayListOf<KoinMetaData.Module>()
        forEach { module ->
            module.componentsScan.forEach { scan ->
                when (scan.packageName) {
                    "" -> emptyScanList.add(module)
                    else -> if (moduleList.anyMatch(scan.packageName)) {
                        if (module.isActual || !module.isExpect){
                            moduleList[scan.packageName] = module
                        }
                    } else {
                        moduleList[scan.packageName] = module
                    }
                }
            }
        }
        return moduleList.values + emptyScanList
    }

    private fun scanFunctionComponents(
        resolver: KoinResolver
    ) {
        logger.logging("scan functions ...")

        val definitions = resolver.getValidDefinitionSymbols()
            .filterIsInstance<KoinFunction>()
            .mapNotNull { functionMetadataScanner.createFunctionDefinition(it) }
            .toList()

        definitions.forEach { addToModule(it, defaultModule, currentIndex) }
    }

    private fun scanClassComponents(
        resolver: KoinResolver
    ) {
        logger.logging("scan definitions ...")

        val definitions = resolver.getValidDefinitionSymbols()
            .filterIsInstance<KoinClass>()
            .map { componentMetadataScanner.createClassDefinition(it) }
            .toList()
        definitions.forEach { addToModule(it, defaultModule, currentIndex) }
    }

    private fun buildModuleLookupCache(modules: List<KoinMetaData.Module>): Map<String, KoinMetaData.Module> {
        val cache = mutableMapOf<String, KoinMetaData.Module>()
        modules.forEach { module ->
            module.componentsScan.forEach { scan ->
                if (scan.packageName.isNotEmpty()) {
                    cache[scan.packageName] = module
                }
            }
        }
        return cache
    }
    
    private fun findModuleForDefinition(
        definitionPackage: String,
        modules: List<KoinMetaData.Module>,
        defaultModule: KoinMetaData.Module?
    ): KoinMetaData.Module? {
        // Try cache first for exact package match
        moduleCache[definitionPackage]?.let { return it }
        
        // Try parent package matches in cache
        var currentPackage = definitionPackage
        while (currentPackage.contains('.')) {
            currentPackage = currentPackage.substringBeforeLast('.')
            moduleCache[currentPackage]?.let { 
                if (it.acceptDefinition(definitionPackage)) return it 
            }
        }
        
        // Fallback to original linear search if not found in cache
        return modules.firstOrNull { it.acceptDefinition(definitionPackage) } ?: defaultModule
    }

    private fun addToModule(
        definition: KoinMetaData.Definition,
        defaultModule: KoinMetaData.Module,
        modules: List<KoinMetaData.Module>
    ) {
        val definitionPackage = definition.packageName
        val foundModule = findModuleForDefinition(definitionPackage, modules, defaultModule)!!
        val alreadyExists = foundModule.definitions.contains(definition)
        if (!alreadyExists) {
            if (foundModule == defaultModule) {
                logger.logging("No module found for '$definitionPackage.${definition.label}'. Definition is added to 'defaultModule'")
            }
            foundModule.definitions.add(definition)
        } else {
            logger.logging("skip addToModule - definition(class) -> $definition -> module $foundModule - already exists")
        }
    }

    private fun logInvalidEntities(classDeclarationList: List<KoinAnnotated>) {
        classDeclarationList.forEach { logger.logging("Invalid entity: $it") }
    }

    private fun KoinResolver.getInvalidDefinitionSymbols(): List<KoinAnnotated> {
        return DEFINITION_ANNOTATION_LIST_TYPES.flatMap { annotation ->
            this.getSymbolsWithAnnotation(annotation)
                .filter { !it.isValid }
        }
    }

    private fun KoinResolver.getValidDefinitionSymbols(): List<KoinAnnotated> {
        return DEFINITION_ANNOTATION_LIST_TYPES.flatMap { annotation ->
            this.getSymbolsWithAnnotation(annotation)
                .filter { it.isValid }
        }
    }

    private fun KoinResolver.getValidSymbols(annotationName: String): List<KoinAnnotated> {
        return this.getSymbolsWithAnnotation(annotationName)
            .filter { it.isValid }
            .toList()
    }

    private fun KoinResolver.getInvalidSymbols(annotationName: String): List<KoinAnnotated> {
        return this.getSymbolsWithAnnotation(annotationName)
            .filter { !it.isValid }
            .toList()
    }

    fun KoinResolver.getExternalMetaModulesSymbols(): List<KoinResolvedDeclaration> {
        return this.getDeclarationsFromPackage(GenerationConfig.getGenerationPath())
            .filter { a -> a.annotations.any { it.shortName == "MetaModule" } }
            .toList()
    }

    private fun KoinResolver.getExternalDefinitionSymbols(): List<KoinResolvedDeclaration> {
        return this.getDeclarationsFromPackage(GenerationConfig.getGenerationPath())
            .filter { a -> a.annotations.any { it.shortName == DEFINITION_ANNOTATION } }
            .toList()
    }

    companion object {
        private val DEFINITION_ANNOTATION = "ExternalDefinition"
    }
}

