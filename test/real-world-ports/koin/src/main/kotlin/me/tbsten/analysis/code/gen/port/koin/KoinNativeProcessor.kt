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
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/BuilderProcessor.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。SymbolProcessor を AnalysisCodegenProcessor に、Resolver を KoinResolver（KoinResolver.kt）に、CodeGenerator を KoinOutput（KoinOutput.kt）に置き換えた。invalid な宣言の「次のラウンドへ持ち越す」は、engine の defer を使わず、そのファイルを次のラウンドでも読み直す形にした
package me.tbsten.analysis.code.gen.port.koin

import kotlin.time.TimeSource.Monotonic.markNow
import me.tbsten.analysis.code.gen.port.koin.KoinOptions.KOIN_CONFIG_CHECK
import me.tbsten.analysis.code.gen.port.koin.KoinOptions.KOIN_DEFAULT_MODULE
import me.tbsten.analysis.code.gen.port.koin.KoinOptions.KOIN_EXPORT_DEFINITIONS
import me.tbsten.analysis.code.gen.port.koin.KoinOptions.KOIN_GENERATION_PACKAGE
import me.tbsten.analysis.code.gen.port.koin.KoinOptions.KOIN_LOG_TIMES
import me.tbsten.analysis.code.gen.port.koin.KoinOptions.KOIN_USE_COMPOSE_VIEWMODEL
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtFile

internal class KoinNativeProcessor(
    private val logger: CodegenLogger,
    private val options: Map<String, String>,
) : AnalysisCodegenProcessor {
    private val output = KoinOutput()
    private val tagResolver = TagResolver()
    private val isViewModelMPActive = isKoinViewModelMPActive()
    private val koinCodeGenerator = KoinCodeGenerator(output, logger, isViewModelMPActive, tagResolver)
    private val koinMetaDataScanner = KoinMetaDataScanner(logger)
    private val metaTagScanner = KoinTagMetaDataScanner(logger)

    /** KSP の「次のラウンドへ持ち越した宣言」を持つファイル（engine の defer は、解決できないまま残ると error になるので使わない）。 */
    private val retryPaths = LinkedHashSet<String>()

    override fun process(context: AnalysisCodegenRoundContext) {
        val files =
            if (context.round == 1) {
                context.allFiles
            } else {
                val fresh = context.newFiles
                val freshPaths = fresh.mapTo(HashSet()) { it.virtualFilePath }
                fresh + context.allFiles.filter { it.virtualFilePath in retryPaths && it.virtualFilePath !in freshPaths }
            }
        analyze(context.sourceSet.module) {
            val resolver = KoinResolver(this, files)
            val invalid = process(resolver)
            retryPaths.clear()
            invalid.mapTo(retryPaths) { (it.psi.containingFile as KtFile).virtualFilePath }
        }
        output.flushTo(context.codeGenerator)
    }

    private fun process(resolver: KoinResolver): List<KoinAnnotated> {
        initComponents(resolver)

        val doLogTimes = doLogTimes()

        GenerationConfig.reset()
        GenerationConfig.setGenerationPath(getCustomGenerationPackage())

        val mainTime = if (doLogTimes) markNow() else null
        logger.logging("Scan symbols ...")

        val invalidSymbols = koinMetaDataScanner.findInvalidSymbols(resolver)
        if (invalidSymbols.isNotEmpty()) {
            logger.logging("Invalid symbols found (${invalidSymbols.size}), waiting for next round")
            return invalidSymbols
        }

        val defaultModule = KoinMetaData.Module(
            packageName = "",
            name = "defaultModule",
            isDefault = true,
        )

        logger.logging("Build metadata ...")
        val moduleList = koinMetaDataScanner.scanKoinModulesAndDefinitions(
            defaultModule,
            resolver
        )
        val applications = koinMetaDataScanner.scanApplicationsAndConfigurations(
            resolver,
            moduleList
        )

        val doExportDefinitions = doExportDefinitions()
        if (!doExportDefinitions && defaultModule.definitions.isNotEmpty()){
            logger.warn("Skip definitions export ...")
            defaultModule.definitions.clear()
        }

        val monitoredDefinitions = (moduleList+defaultModule).flatMap { it.definitions }.filter { it.isMonitored }.filterIsInstance<KoinMetaData.Definition.ClassDefinition>()
        koinCodeGenerator.generateProxies(monitoredDefinitions)

        logger.logging("Generate code ...")
        koinCodeGenerator.generateModules(moduleList, defaultModule, isDefaultModuleActive(), doExportDefinitions)
        koinCodeGenerator.generateApplications(applications)

        val isConfigCheckActive = isConfigCheckActive()
        // Tags are used to verify generated content (KMP)
        // Pre-compute batch tag existence for all components before writing
        val allDefinitions = moduleList.flatMap { it.definitions } + defaultModule.definitions
        tagResolver.batchCheckTagsExist(moduleList, allDefinitions, applications)

        KoinTagWriter(output, logger, tagResolver)
            .writeAllTags(moduleList, defaultModule, applications)

        if (doLogTimes && mainTime != null) {
            mainTime.elapsedNow()
            logger.warn("Koin Configuration Generated in ${mainTime.elapsedNow()}")
        }

        val isAlreadyGenerated = output.generatedFile.isEmpty()

        if(isDefaultModuleActive() && !isAlreadyGenerated) {
            logger.warn("[Deprecation] 'defaultModule' generation is deprecated. Use KSP argument arg(\"KOIN_DEFAULT_MODULE\",\"true\") to activate default module generation.")
        }

        //TODO Configuration check is associated to a configuration & modules
        if (isConfigCheckActive && isAlreadyGenerated) {
            logger.warn("Koin Configuration Check ...")
            val checkTime = if (doLogTimes) markNow() else null

            val invalidsMetaSymbols = metaTagScanner.findInvalidSymbols()
            if (invalidsMetaSymbols.isNotEmpty()) {
                logger.logging("Invalid symbols found (${invalidsMetaSymbols.size}), waiting for next round")
                return invalidSymbols
            }

            KoinConfigChecker(logger, tagResolver).apply {
                verify(
                    metaTagScanner.findMetaModules(),
                    metaTagScanner.findMetaDefinitions()
                    )
            }

            if (doLogTimes && checkTime != null) {
                checkTime.elapsedNow()
                logger.warn("Koin Configuration Check done in ${checkTime.elapsedNow()}")
            }
        }
        return emptyList()
    }

    private fun initComponents(resolver: KoinResolver) {
        tagResolver.resolver = resolver
        metaTagScanner.resolver = resolver
    }

    private fun isConfigCheckActive(): Boolean {
        return options.getOrDefault(KOIN_CONFIG_CHECK.name, "false") == true.toString()
    }

    // Allow to disable usage of ViewModel MP API and
    private fun isKoinViewModelMPActive(): Boolean {
        val option = options.getOrDefault(KOIN_USE_COMPOSE_VIEWMODEL.name, "true") == true.toString()
        if (!option) {
            logger.warn("[Deprecation] 'KOIN_USE_COMPOSE_VIEWMODEL' is now enabled by default. Please use 'KOIN_USE_COMPOSE_VIEWMODEL' = true, to activate latest ViewModel API with '${KOIN_VIEWMODEL.import}'")
        }
        return option
    }

    private fun isDefaultModuleActive(): Boolean {
        return options.getOrDefault(KOIN_DEFAULT_MODULE.name, "false") == true.toString()
    }

    private fun doLogTimes(): Boolean {
        return options.getOrDefault(KOIN_LOG_TIMES.name, "false") == true.toString()
    }

    private fun getCustomGenerationPackage(): String? {
        return options.getOrDefault(KOIN_GENERATION_PACKAGE.name, null)
    }

    private fun doExportDefinitions(): Boolean {
        return options.getOrDefault(KOIN_EXPORT_DEFINITIONS.name, "true") == true.toString()
    }
}
