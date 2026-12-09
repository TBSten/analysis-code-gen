package me.tbsten.analysis.code.gen.gradle

import me.tbsten.analysis.code.gen.model.AnalysisConfig
import me.tbsten.analysis.code.gen.model.CompilationModel
import me.tbsten.analysis.code.gen.model.CompilerOptionsModel
import me.tbsten.analysis.code.gen.model.DeferredSeverityModel
import me.tbsten.analysis.code.gen.model.ExecutionUnitModel
import me.tbsten.analysis.code.gen.model.OutputDirsModel
import me.tbsten.analysis.code.gen.model.PlatformKind
import me.tbsten.analysis.code.gen.model.ProcessingScopeModel
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.model.SourceSetModel
import me.tbsten.analysis.code.gen.model.UnitKind
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.plugins.ide.idea.model.IdeaModel
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinSingleTargetExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilationWithResources
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool
import java.io.File

/**
 * KGP（と AGP の組み込み Kotlin）の SourceSet / Compilation から実行単位を作り、タスクを登録する（ADR-016、ADR-063）。
 *
 * - 実行単位ごとの Configuration は、Kotlin の SourceSet / Compilation が現れた時点で作る（`dependencies { }` から使えるように）
 * - タスクはプロジェクトの評価が終わってから、Processor のある実行単位だけ登録する（GRD-27）
 * - SourceSet 単位の生成物はその SourceSet に、Compilation 単位の生成物はその Compilation のコンパイルタスクだけに足す（KMP-13）
 */
internal class AnalysisCodegenKotlinWiring(
    private val project: Project,
    private val extension: AnalysisCodegenExtension,
    private val runtime: AnalysisCodegenRuntime,
) {
    private lateinit var kotlin: KotlinProjectExtension
    private var evaluated = false
    private val pending = mutableListOf<() -> Unit>()

    /** SourceSet 名 → その SourceSet 単位のタスク（上流の生成物をたどるため）。 */
    private val sourceSetUnits = mutableMapOf<String, TaskProvider<AnalysisCodegenTask>>()

    /** Android の Variant 名 → その Variant のソースディレクトリ（AGP の Variant API から集める。GRD-12）。 */
    private val androidVariantSources = mutableMapOf<String, AndroidVariantSources>()
    private var androidVariantsHooked = false

    private val eagerRegistration: Boolean
        get() = (kotlin as? KotlinSingleTargetExtension<*>)?.target?.platformType == KotlinPlatformType.jvm

    private val generatedRoot get() = project.layout.buildDirectory.dir("generated/analysisCodeGen")

    fun wire(kotlin: KotlinProjectExtension) {
        this.kotlin = kotlin
        checkKotlinVersion()
        val root = runtime.processorConfiguration(ROOT_CONFIGURATION)
        root.description = "analysisCodeGen の Processor（ルートの SourceSet: main / commonMain）"

        eachKotlinSourceSet { sourceSet ->
            extension.sourceSets.maybeCreate(sourceSet.name)
            val configuration = runtime.processorConfiguration(AnalysisCodegenNaming.sourceSetConfigurationName(sourceSet.name))
            addProcessorDependencies(configuration, extension.sourceSets.getByName(sourceSet.name))
            if (sourceSet.name == "main" || sourceSet.name == "commonMain") configuration.extendsFrom(root)
            // kotlin("jvm") は SourceSet も Compilation も plugin を適用した時点で決まるので、すぐタスクを登録する（GCC-04: 評価前に入力を調べる）。
            // KMP・Android はターゲットと Variant が評価の途中で増えるので、評価のあとに登録する
            if (eagerRegistration) {
                registerSourceSetUnit(sourceSet, configuration)
            } else {
                whenEvaluated {
                    registerSourceSetUnit(sourceSet, configuration)
                }
            }
        }
        listOf("com.android.application", "com.android.library").forEach { id ->
            project.pluginManager.withPlugin(id) { collectAndroidVariantSources() }
        }
        // KMP のターゲットは kotlin { jvm() } を評価するときに増えるので、今あるものではなく all で受ける
        allTargets { target ->
            target.compilations.all { compilation ->
                if (target.isMetadata()) return@all
                val unitName = AnalysisCodegenNaming.compilationUnitName(target.unitTargetName(), compilation.name)
                val spec = extension.compilations.maybeCreate(unitName)
                val configuration =
                    runtime.processorConfiguration(
                        AnalysisCodegenNaming.compilationConfigurationName(target.unitTargetName(), compilation.name),
                    )
                addProcessorDependencies(configuration, spec)
                whenEvaluated { registerCompilationUnit(compilation, unitName, configuration) }
            }
        }
    }

    /**
     * 利用者の Kotlin が対応表に無ければ、原因と対応する版を出して止める（ベストエフォートの範囲なら警告だけ。VER-01）。
     * AGP の組み込み Kotlin（Kotlin の plugin を自分で適用していない）の版は AGP が決めるので、止めずに警告にする。
     */
    private fun checkKotlinVersion() {
        // ⭐️ -Pacg.kotlin があればその版として診断する（テスト用。存在しない新しすぎる版は KGP を取れないため、フィクスチャは別の KGP で動かす。VER-01）
        val used =
            project.providers
                .gradleProperty("acg.kotlin")
                .orNull
                ?.takeIf { it.isNotBlank() } ?: project.getKotlinPluginVersion()
        val builtIn = KOTLIN_USER_PLUGIN_IDS.none { project.pluginManager.hasPlugin(it) }
        when (val verdict = runtime.kotlinVersionSupport.check(used)) {
            AnalysisCodegenKotlinVersionSupport.Verdict.Supported -> Unit
            is AnalysisCodegenKotlinVersionSupport.Verdict.BestEffort -> project.logger.warn("w: ${verdict.message}")
            is AnalysisCodegenKotlinVersionSupport.Verdict.Unsupported ->
                if (builtIn) {
                    project.logger.warn("w: ${verdict.message}。AGP の組み込み Kotlin の版は AGP が決める（KGP を classpath に足すと変えられる）")
                } else {
                    throw GradleException(verdict.message)
                }
        }
    }

    fun onEvaluated() {
        evaluated = true
        val actions = pending.toList()
        pending.clear()
        actions.forEach { it() }
        warnUnknownSpecs()
    }

    private fun whenEvaluated(action: () -> Unit) {
        if (evaluated) action() else pending += action
    }

    private fun targets(): Collection<KotlinTarget> =
        when (val k = kotlin) {
            is KotlinMultiplatformExtension -> k.targets
            is KotlinSingleTargetExtension<*> -> listOf(k.target)
            else -> emptyList()
        }

    private fun allTargets(action: (KotlinTarget) -> Unit) {
        when (val k = kotlin) {
            is KotlinMultiplatformExtension -> k.targets.all(action)
            is KotlinSingleTargetExtension<*> -> action(k.target)
            else -> Unit
        }
    }

    /**
     * Kotlin の SourceSet を 1 つずつ受ける。Android の拡張（`kotlin("android")`）は、Kotlin 2.5 の KGP が `sourceSets` を読むとエラーにする
     * （「Use source set alternative provided by Android Gradle Plugin」、KT-74451）。そのため Android は Compilation が持つ SourceSet から集める。
     * Variant の Compilation に SourceSet（`main` など）が足されるのは AGP が Variant を作ってからなので、評価のあとにもう一度拾う（ADR-139）。
     */
    private fun eachKotlinSourceSet(action: (KotlinSourceSet) -> Unit) {
        if (kotlin !is KotlinAndroidExtension) {
            kotlin.sourceSets.all(action)
            return
        }
        val seen = mutableSetOf<String>()

        fun visit(compilation: KotlinCompilation<*>) {
            compilation.allKotlinSourceSets.filter { seen.add(it.name) }.forEach(action)
        }
        allTargets { target -> target.compilations.all { visit(it) } }
        whenEvaluated { targets().flatMap { it.compilations }.forEach { visit(it) } }
    }

    /** プロジェクトにある Kotlin の SourceSet の名前（[eachKotlinSourceSet] と同じ集め方）。 */
    private fun kotlinSourceSetNames(): Set<String> =
        if (kotlin is KotlinAndroidExtension) {
            targets()
                .flatMap { it.compilations }
                .flatMap { it.allKotlinSourceSets }
                .map { it.name }
                .toSet()
        } else {
            kotlin.sourceSets.names
        }

    private fun KotlinTarget.isMetadata(): Boolean = platformType == KotlinPlatformType.common

    /** 単一ターゲット（kotlin("jvm")・Android）は target 名を名前に入れない（`main`、`freeDebug`。ADR-016）。 */
    private fun KotlinTarget.unitTargetName(): String = if (kotlin is KotlinMultiplatformExtension) targetName else ""

    private fun addProcessorDependencies(
        configuration: Configuration,
        spec: AnalysisCodegenUnitSpecBase,
    ) {
        configuration.dependencies.addAllLater(
            spec.processorNotations.map { notations ->
                notations.map { n -> project.dependencies.create(if (n is Provider<*>) n.get()!! else n) }
            },
        )
    }

    private fun warnUnknownSpecs() {
        val known = kotlinSourceSetNames()
        extension.sourceSets
            .filter { it.name !in known && it.processorNotations.get().isNotEmpty() }
            .forEach { project.logger.warn("w: analysisCodeGen: SourceSet '${it.name}' はプロジェクト '${project.path}' に無いので無視する") }
    }

    // --- SourceSet 単位 ---

    private fun registerSourceSetUnit(
        sourceSet: KotlinSourceSet,
        configuration: Configuration,
    ) {
        val name = sourceSet.name
        val outputRel = AnalysisCodegenNaming.sourceSetOutputDir(name)
        // kotlin("jvm") は Processor が無い SourceSet のタスクも登録する（NO-SOURCE になる。GRD-27）。前の生成物はそのとき Gradle が消す（OUT-02）。
        // KMP・Android は、Processor が無く前の生成物も残っていない SourceSet のタスクを作らない。作ると、iosMain だけに Processor を付けても
        // commonMain のタスクが全ターゲットの compile に付いて影響する（KMP-21）。解析に使う Compilation が無い SourceSet も飛ばす
        if (!eagerRegistration &&
            configuration.allDependencies.isEmpty() &&
            (!hasStaleOutput(outputRel) || runCatching { analysisCompilationOf(sourceSet) }.isFailure)
        ) {
            return
        }
        val spec = extension.sourceSets.getByName(name)
        val taskName = AnalysisCodegenNaming.sourceSetTaskName(name)
        val task =
            project.tasks.register(taskName, AnalysisCodegenTask::class.java) { t ->
                t.description = "analysisCodeGen: SourceSet '$name' の Processor を動かす"
                val compilation = analysisCompilationOf(sourceSet)
                configureCommon(t, name, outputRel, "sourceSets/$name", configuration, spec)
                configureAnalysis(t, compilation, ownSourceSet = name)
                t.modelSkeleton.set(
                    // Android の Variant のソースは AGP が Variant を作ってから分かるので、遅らせて組み立てる
                    project.provider {
                        skeleton(
                            unit = name,
                            kind = UnitKind.SourceSet,
                            compilation = compilation,
                            scope =
                                when (spec.processingScope.value.getOrElse(ProcessingScope.Own)) {
                                    ProcessingScope.Own -> ProcessingScopeModel.Own
                                    ProcessingScope.IncludeDependsOn -> ProcessingScopeModel.IncludeDependsOn
                                },
                            outputRel = outputRel,
                            workRel = "sourceSets/$name",
                            ownSourceSet = name,
                        )
                    },
                )
            }
        sourceSetUnits[name] = task
        registerSourceSetOutputs(sourceSet, task, outputRel)
        runBeforeIdeImport(task)
    }

    /**
     * Processor を外した実行単位に、前の生成物が残っているか（OUT-02）。残っていればタスクを登録する。Processor が空のタスクは
     * NO-SOURCE になり、Gradle が前回の出力を消す。消えたあとの設定では出力が無いので、タスクは登録されない（ADR-016・075）。
     */
    private fun hasStaleOutput(outputRel: String): Boolean {
        val dir = generatedRoot.get().asFile.resolve(outputRel)
        return dir.isDirectory && dir.walkTopDown().any { it.isFile }
    }

    /**
     * SourceSet の解析に使う Compilation。その SourceSet を既定にする Compilation があればそれ（`jvmMain` → jvm の main）、
     * 共有の SourceSet（`commonMain` など）なら同じ名前の metadata の Compilation（KMP-07）。
     */
    private fun analysisCompilationOf(sourceSet: KotlinSourceSet): KotlinCompilation<*> {
        val all = targets().flatMap { it.compilations }
        return all.firstOrNull { !it.target.isMetadata() && it.defaultSourceSet == sourceSet && it.name == "main" }
            ?: all.firstOrNull { !it.target.isMetadata() && it.defaultSourceSet == sourceSet }
            ?: all.firstOrNull { it.target.isMetadata() && it.name == sourceSet.name }
            ?: all.firstOrNull { sourceSet in it.allKotlinSourceSets }
            ?: error("analysisCodeGen: SourceSet '${sourceSet.name}' を含む Compilation が無い")
    }

    private fun registerSourceSetOutputs(
        sourceSet: KotlinSourceSet,
        task: TaskProvider<AnalysisCodegenTask>,
        outputRel: String,
    ) {
        val kotlinDir = outputDir(outputRel, "kotlin", task)
        val javaDir = outputDir(outputRel, "java", task)
        val resourcesDir = outputDir(outputRel, "resources", task)
        sourceSet.kotlin.srcDir(kotlinDir)
        val javaSourceSet = javaSourceSets()?.findByName(sourceSet.name)
        if (javaSourceSet != null) {
            javaSourceSet.java.srcDir(javaDir)
            javaSourceSet.resources.srcDir(resourcesDir)
        } else {
            sourceSet.resources.srcDir(resourcesDir)
        }
        registerIdeaSourceRoots(sourceSet.name, outputRel)
    }

    /**
     * IDE が生成ディレクトリをソースルート（生成物の印付き）として読むよう、idea の module に足す（GRD-04）。
     * Gradle の IdeaProject モデルは idea plugin を適用して作られるので、適用されたときに足す。
     * KMP の SourceSet は KGP が IDE 向けの情報に写す（KMP-25）ので、idea の module を持つ単一ターゲットだけが対象になる。
     */
    private fun registerIdeaSourceRoots(
        sourceSetName: String,
        outputRel: String,
    ) {
        project.pluginManager.withPlugin("idea") {
            val module = project.extensions.getByType(IdeaModel::class.java).module
            val dirs = listOf("kotlin", "java").map { generatedRoot.get().asFile.resolve("$outputRel/$it") }
            module.generatedSourceDirs = module.generatedSourceDirs.orEmpty() + dirs
            if (sourceSetName == "test" || sourceSetName.endsWith("Test")) {
                module.testSources.from(dirs)
            } else {
                module.sourceDirs = module.sourceDirs.orEmpty() + dirs
            }
        }
    }

    // --- Compilation 単位 ---

    private fun registerCompilationUnit(
        compilation: KotlinCompilation<*>,
        unitName: String,
        configuration: Configuration,
    ) {
        val outputRel = AnalysisCodegenNaming.compilationOutputDir(unitName)
        if (configuration.allDependencies.isEmpty() && !hasStaleOutput(outputRel)) return
        val spec = extension.compilations.getByName(unitName)
        val taskName = AnalysisCodegenNaming.compilationTaskName(compilation.target.unitTargetName(), compilation.name)
        val task =
            project.tasks.register(taskName, AnalysisCodegenTask::class.java) { t ->
                t.description = "analysisCodeGen: Compilation '$unitName' の Processor を動かす"
                configureCommon(t, unitName, outputRel, "compilations/$unitName", configuration, spec)
                configureAnalysis(t, compilation, ownSourceSet = null)
                t.modelSkeleton.set(
                    // Android の Variant のソースは AGP が Variant を作ってから分かるので、遅らせて組み立てる
                    project.provider {
                        skeleton(
                            unit = unitName,
                            kind = UnitKind.Compilation,
                            compilation = compilation,
                            scope = ProcessingScopeModel.Own,
                            outputRel = outputRel,
                            workRel = "compilations/$unitName",
                            ownSourceSet = null,
                        )
                    },
                )
            }
        // 生成物はこの Compilation のコンパイルタスクだけが読む。SourceSet に足すと、同じ SourceSet を含むほかの Compilation にも漏れる（KMP-13）
        val kotlinDir = outputDir(outputRel, "kotlin", task)
        compilation.compileTaskProvider.configure { compile ->
            (compile as? KotlinCompileTool)?.source(kotlinDir)
        }
        registerCompilationDirForIde(compilation, kotlinDir)
        runBeforeIdeImport(task)
        runBeforeAndroidSourceConsumers(compilation, unitName, task)
        val resourcesDir = outputDir(outputRel, "resources", task)
        (compilation as? KotlinCompilationWithResources<*>)?.processResourcesTaskName?.let { name ->
            if (name in project.tasks.names) {
                project.tasks.named(name, ProcessResources::class.java).configure { it.from(resourcesDir) }
            }
        }
    }

    /**
     * Variant API に静的に足した生成ディレクトリ（[registerGeneratedDirToVariant]）は、AGP のタスクにとって「出力元の分からない入力」になる。
     * Gradle の検証（implicit dependency）で落ちないよう、Variant のソースを読む AGP のタスクに生成タスクへの依存を足す（GRD-11・14）。
     */
    private fun runBeforeAndroidSourceConsumers(
        compilation: KotlinCompilation<*>,
        unitName: String,
        task: TaskProvider<AnalysisCodegenTask>,
    ) {
        if (compilation.platformType != KotlinPlatformType.androidJvm) return
        val variant = unitName.replaceFirstChar { it.uppercaseChar() }
        val consumers =
            setOf(
                "extract${variant}Annotations",
                "lintAnalyze$variant",
                "lintVitalAnalyze$variant",
                "generate${variant}LintModel",
                "generate${variant}LintVitalModel",
                "generate${variant}LintReportModel",
            )
        project.tasks.matching { it.name in consumers }.configureEach { it.dependsOn(task) }
    }

    /** IDE の Gradle 同期（KGP の prepareKotlinIdeaImport）の前に生成しておく。IDE が生成ディレクトリの中身を見られるようにする（KMP-25）。 */
    private fun runBeforeIdeImport(task: TaskProvider<AnalysisCodegenTask>) {
        project.tasks.matching { it.name == "prepareKotlinIdeaImport" }.configureEach { it.dependsOn(task) }
    }

    /**
     * KMP の IDE インポートは SourceSet の srcDirs を読む（KMP-25）ので、Compilation の生成ディレクトリを SourceSet にも見せる。
     * ただし、その SourceSet を含む Compilation が 1 つだけのときに限る。複数あると、ほかの Compilation にも漏れる（KMP-13）。
     */
    private fun registerCompilationDirForIde(
        compilation: KotlinCompilation<*>,
        kotlinDir: FileCollection,
    ) {
        if (kotlin !is KotlinMultiplatformExtension) return
        val sourceSet = compilation.defaultSourceSet
        val owners = targets().flatMap { it.compilations }.count { sourceSet in it.allKotlinSourceSets }
        if (owners == 1) sourceSet.kotlin.srcDir(kotlinDir)
    }

    // --- タスクの設定 ---

    private fun configureCommon(
        t: AnalysisCodegenTask,
        unitName: String,
        outputRel: String,
        workRel: String,
        configuration: Configuration,
        spec: AnalysisCodegenUnitSpecBase,
    ) {
        t.group = "analysisCodeGen"
        t.unitName.set(unitName)
        t.projectDirectory.set(project.layout.projectDirectory)
        t.buildRootDirectory.set(project.rootProject.layout.projectDirectory)
        t.kotlinOutputDir.set(generatedRoot.map { it.dir("$outputRel/kotlin") })
        t.javaOutputDir.set(generatedRoot.map { it.dir("$outputRel/java") })
        t.resourcesOutputDir.set(generatedRoot.map { it.dir("$outputRel/resources") })
        t.workDir.set(project.layout.buildDirectory.dir("analysisCodeGen/$workRel"))

        // オプション: グローバル < 実行単位（ADR-016）
        t.options.putAll(extension.args)
        t.options.putAll(spec.args)

        t.processorClasspath.from(configuration)
        t.processorGraph.set(configuration.incoming.resolutionResult.rootComponent)
        t.processorArtifacts.set(
            configuration.incoming.artifacts.resolvedArtifacts.map { artifacts ->
                artifacts.map { ProcessorArtifact(it.id.componentIdentifier.displayName, it.file) }
            },
        )
        t.runtimeClasspath.from(runtime.runtime)
        // ⭐️ AA 一式の jar は座標を入力にし、自前の jar だけ中身を fingerprint する（ADR-173）
        val runtimeArtifacts = runtime.runtime.incoming.artifacts.resolvedArtifacts
        t.ownRuntimeClasspath.from(runtimeArtifacts.map { artifacts -> artifacts.filter { it.isOwnArtifact() }.map { it.file } })
        t.runtimeThirdPartyKey.set(
            runtimeArtifacts.map { artifacts ->
                artifacts.filterNot { it.isOwnArtifact() }.map { "${it.id.componentIdentifier.displayName}/${it.file.name}" }.sorted()
            },
        )
        // Configuration そのものを lambda に捕まえると Configuration Cache に載らない（上流が cache を有効にしている場合）。ファイルの集まりだけを持つ
        val bridgeFiles = runtime.kspBridgeRuntime.incoming.files
        t.kspBridgeClasspath.from(
            configuration.incoming.artifacts.resolvedArtifacts.map { artifacts ->
                if (artifacts.any { with(AnalysisCodegenTask) { it.file.hasService(AnalysisCodegenTask.KSP_PROVIDER_SERVICE) } }) {
                    bridgeFiles.files
                } else {
                    emptySet()
                }
            },
        )

        t.analysisApiVersion.set(runtime.analysisApiVersion)
        t.maxRounds.set(extension.maxRounds)
        t.unresolvedDeferred.set(extension.unresolvedDeferred)
        t.kspProcessingMode.set(extension.kspBridge.processingMode)
        t.kspVersionCheck.set(extension.kspBridge.kspVersionCheck)
        t.kspIncremental.set(
            project.providers
                .gradleProperty("ksp.incremental")
                .map { it.toBoolean() }
                .orElse(true),
        )
        t.kspIncrementalLog.set(
            project.providers
                .gradleProperty("ksp.incremental.log")
                .map { it.toBoolean() }
                .orElse(false),
        )
        t.kspProperties.set(project.providers.gradlePropertiesPrefixedBy("ksp."))
        t.workerIsolation.set(extension.worker.isolation)
        t.workerMaxHeapSize.set(extension.worker.maxHeapSize)
        t.workerJvmArgs.set(extension.worker.jvmArgs)
    }

    /** 解析の入力: ソース・上流の生成物・クラスパス。 */
    private fun configureAnalysis(
        t: AnalysisCodegenTask,
        compilation: KotlinCompilation<*>,
        ownSourceSet: String?,
    ) {
        val closure = compilation.allKotlinSourceSets
        val dirs = closure.flatMap { kotlinRoots(it) + javaRoots(it) }.distinct()
        t.sources.from(project.files(dirs).asFileTree.matching { it.include("**/*.kt", "**/*.java") })
        androidVariantSources[compilation.name]?.takeIf { compilation.platformType == KotlinPlatformType.androidJvm }?.let { android ->
            t.sources.from(project.files(android.all).asFileTree.matching { it.include("**/*.kt", "**/*.java") })
        }
        // SourceSet 単位は上流（dependsOn の閉包）の生成物だけを入力にする。Compilation 全体の SourceSet を入れると、
        // webMain ← jsMain のように下流の SourceSet のタスクを入力にして循環する（BKMP-02、PBT-04）
        val upstreamSets = upstreamNames(closure, ownSourceSet)
        closure
            .filter { it.name != ownSourceSet && (upstreamSets == null || it.name in upstreamSets) }
            .mapNotNull { sourceSetUnits[it.name] }
            .forEach { upstream ->
                t.upstreamGenerated.from(upstream.flatMap { it.kotlinOutputDir }, upstream.flatMap { it.javaOutputDir })
            }
        // Processor が読むかもしれないリソース（外部入力。INC-12）。変わったらタスクを再実行し、エンジンが宣言された外部入力かを判定する
        t.resourceInputs.from(
            closure.flatMap { s -> resourceRoots(s) }.distinct(),
        )
        t.freeCompilerArgs.set(compilation.compilerOptions.options.freeCompilerArgs)
        if (compilation.platformType == KotlinPlatformType.jvm || compilation.platformType == KotlinPlatformType.androidJvm) {
            (compilation.compilerOptions.options as? KotlinJvmCompilerOptions)?.let { options ->
                t.jvmTarget.set(options.jvmTarget.map { it.target })
            }
        }
        t.compileClasspath.from(compileDependencies(compilation))
        t.projectClasspath.from(projectDependencies(compilation))
        t.rerunTasks.set(project.gradle.startParameter.isRerunTasks)
        t.compileClasspath.from(androidBootClasspath(compilation))
        t.friendPaths.from(compilation.associatedCompilations.map { it.output.classesDirs })
        jvmLauncher(compilation)?.let(t.javaLauncher::convention)
    }

    /** [sourceSet] が（直接・間接に）dependsOn している SourceSet の名前。自分は含まない。 */
    private fun dependsOnClosure(sourceSet: KotlinSourceSet): Set<String> {
        val result = linkedSetOf<String>()
        val queue = ArrayDeque(sourceSet.dependsOn)
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (result.add(next.name)) queue.addAll(next.dependsOn)
        }
        return result
    }

    /**
     * SourceSet 単位の実行が上流として読む SourceSet の名前（自分の `dependsOn` を遡ったもの）。Compilation 単位なら null（全部）。
     * Compilation に含まれる下流の SourceSet まで上流にすると、1 ターゲットだけの階層で commonMain と jvmMain のタスクが循環する（PBT-04）。
     */
    private fun upstreamNames(
        closure: Set<KotlinSourceSet>,
        ownSourceSet: String?,
    ): Set<String>? {
        if (ownSourceSet == null) return null
        val own = closure.firstOrNull { it.name == ownSourceSet } ?: return emptySet()
        return dependsOnClosure(own)
    }

    /**
     * JVM の Compilation が使う JDK。java の toolchain（kotlin { jvmToolchain() } も同じものを設定する）に従い、
     * 指定が無ければ Gradle を動かしている JDK になる。Android も渡す。android.jar は `javax.annotation.processing.Generated` などの JDK 固有のクラスを
     * 持たず、KSP2 はこれを JDK から解決する。解決できないと Room が `@Generated` を付けず、生成物が KSP2 と変わる（RW-ROM-B2、ADR-100）。
     */
    private fun jvmLauncher(compilation: KotlinCompilation<*>): Provider<JavaLauncher>? {
        if (compilation.platformType != KotlinPlatformType.jvm && compilation.platformType != KotlinPlatformType.androidJvm) return null
        val toolchains = project.extensions.findByType(JavaToolchainService::class.java) ?: return null
        val java = project.extensions.findByType(JavaPluginExtension::class.java)
        return if (java != null) toolchains.launcherFor(java.toolchain) else toolchains.launcherFor { }
    }

    /**
     * Compilation のコンパイルクラスパス。Android は依存のモジュールが AAR・クラスの JAR など複数の形を出すので、
     * Configuration をそのまま解決すると形を選べずに失敗する。AGP のコンパイルと同じくクラスの JAR（`android-classes-jar`）を選ぶ（GRD-12）
     */
    private fun compileDependencies(compilation: KotlinCompilation<*>): FileCollection {
        if (compilation.platformType != KotlinPlatformType.androidJvm) return compilation.compileDependencyFiles
        val configuration =
            project.configurations.findByName(compilation.compileDependencyConfigurationName)
                ?: return compilation.compileDependencyFiles
        return configuration.incoming
            .artifactView { view ->
                view.attributes { it.attribute(ARTIFACT_TYPE, "android-classes-jar") }
            }.files
    }

    /**
     * [compileDependencies] のうち、同じビルドの別プロジェクトの出力（プロジェクト依存）。変わったときは名前の参照で影響を絞る（INC-16、ADR-075）。
     * 外部ライブラリが変わったときは全件処理になる。解決できない構成では空（= 全件処理の側に倒れる）。
     */
    private fun projectDependencies(compilation: KotlinCompilation<*>): FileCollection {
        val configuration =
            project.configurations.findByName(compilation.compileDependencyConfigurationName) ?: return project.files()
        return configuration.incoming
            .artifactView { view ->
                view.isLenient = true
                view.componentFilter { it is ProjectComponentIdentifier }
                if (compilation.platformType == KotlinPlatformType.androidJvm) {
                    view.attributes { it.attribute(ARTIFACT_TYPE, "android-classes-jar") }
                }
            }.files
    }

    /**
     * Android の boot classpath（android.jar）。KGP の compileDependencyFiles には入らないことがあるので、
     * AGP の `androidComponents.sdkComponents.bootClasspath` から足す（AGP の API には依存しないようリフレクションで読む。GRD-12）。
     */
    private fun androidBootClasspath(compilation: KotlinCompilation<*>): FileCollection {
        if (compilation.platformType != KotlinPlatformType.androidJvm) return project.files()
        val components = project.extensions.findByName("androidComponents") ?: return project.files()
        val bootClasspath =
            runCatching {
                val sdk = components.javaClass.getMethod("getSdkComponents").invoke(components)
                sdk.javaClass.getMethod("getBootClasspath").invoke(sdk) as Provider<*>
            }.getOrNull() ?: return project.files()
        return project.files(bootClasspath)
    }

    // --- ProjectModel の骨格 ---

    private fun skeleton(
        unit: String,
        kind: UnitKind,
        compilation: KotlinCompilation<*>,
        scope: ProcessingScopeModel,
        outputRel: String,
        workRel: String,
        ownSourceSet: String?,
    ): String {
        val compilationName = AnalysisCodegenNaming.compilationUnitName(compilation.target.targetNameForModel(), compilation.name)
        val upstreamSets = upstreamNames(compilation.allKotlinSourceSets, ownSourceSet)
        val sourceSets =
            androidSourceSetModel(compilation)?.let(::listOf) ?: compilation.allKotlinSourceSets.sortedBy { it.name }.map { s ->
                val javaRoots = javaRoots(s)
                SourceSetModel(
                    name = s.name,
                    platform = platformOf(s, compilation),
                    kotlinSourceRoots = (kotlinRoots(s) - javaRoots.toSet()).map(::rel),
                    javaSourceRoots = javaRoots.map(::rel),
                    dependsOn = s.dependsOn.map { it.name }.sorted(),
                    upstreamGeneratedRoots =
                        if (s.name != ownSourceSet && s.name in sourceSetUnits && (upstreamSets == null || s.name in upstreamSets)) {
                            val dir = AnalysisCodegenNaming.sourceSetOutputDir(s.name)
                            listOf("$GENERATED/$dir/kotlin", "$GENERATED/$dir/java")
                        } else {
                            emptyList()
                        },
                )
            }
        val compilationModel =
            CompilationModel(
                name = compilationName,
                targetName = compilation.target.targetName,
                compilationName = compilation.name,
                platform = compilation.platformType.toModel(),
                defaultSourceSet = compilation.defaultSourceSet.name,
                sourceSets = sourceSets.map { it.name }.sorted(),
                classpath = emptyList(),
                friendPaths = emptyList(),
                jdkHome = null,
                // M1 は言語の設定を渡さない（GRD-06・07 は M2）。コンパイルタスクを触るとタスクの依存が循環しやすいため（ADR-063）
                compilerOptions = CompilerOptionsModel(null, null, emptyList(), emptyList(), null),
            )
        val unitModel =
            ExecutionUnitModel(
                name = unit,
                kind = kind,
                target = unit,
                analysisCompilation = compilationName,
                processingScope = scope,
                processors = emptyList(),
                options = emptyMap(),
                outputDirs =
                    OutputDirsModel(
                        kotlin = "$GENERATED/$outputRel/kotlin",
                        java = "$GENERATED/$outputRel/java",
                        resources = "$GENERATED/$outputRel/resources",
                    ),
                // ADR-016: build/analysisCodeGen/{staging,caches}/<unit>/（Compilation は compilations/<名前>。SourceSet と名前が重なるため）
                stagingDir = "$buildDirRel/analysisCodeGen/staging/${workRel.removePrefix("sourceSets/")}",
                cacheDir = "$buildDirRel/analysisCodeGen/caches/${workRel.removePrefix("sourceSets/")}",
            )
        val model =
            ProjectModel(
                schemaVersion = ProjectModel.SCHEMA_VERSION,
                rootDir = ".",
                sourceSets = sourceSets,
                compilations = listOf(compilationModel),
                units = listOf(unitModel),
                analysis = AnalysisConfig("", 0, DeferredSeverityModel.Error, null),
            )
        return AnalysisCodegenTask.MODEL_JSON.encodeToString(ProjectModel.serializer(), model)
    }

    private fun KotlinTarget.targetNameForModel(): String = if (isMetadata()) "" else unitTargetName()

    private fun platformOf(
        sourceSet: KotlinSourceSet,
        compilation: KotlinCompilation<*>,
    ): PlatformKind {
        if (sourceSet == compilation.defaultSourceSet) return compilation.platformType.toModel()
        val platforms =
            targets()
                .filterNot { it.isMetadata() }
                .flatMap { it.compilations }
                .filter { sourceSet in it.allKotlinSourceSets }
                .map { it.platformType }
                .toSet()
        return platforms.singleOrNull()?.toModel() ?: PlatformKind.Common
    }

    private fun KotlinPlatformType.toModel(): PlatformKind =
        when (this) {
            KotlinPlatformType.common -> PlatformKind.Common
            KotlinPlatformType.jvm -> PlatformKind.Jvm
            KotlinPlatformType.androidJvm -> PlatformKind.Android
            KotlinPlatformType.js -> PlatformKind.Js
            KotlinPlatformType.native -> PlatformKind.Native
            KotlinPlatformType.wasm -> PlatformKind.Wasm
        }

    // --- パス ---

    private val buildDirRel: String get() =
        rel(
            project.layout.buildDirectory
                .get()
                .asFile,
        )

    private val GENERATED: String get() = "$buildDirRel/generated/analysisCodeGen"

    private fun rel(file: File): String = file.relativeToOrSelf(project.projectDir).invariantSeparatorsPath

    /** 自分たちの生成物（`build/generated/analysisCodeGen`）は SourceSet のソースとして数えない（GRD-03）。 */
    private fun isGenerated(dir: File): Boolean = dir.startsWith(generatedRoot.get().asFile)

    // --- Android（AGP の組み込み Kotlin）---

    /**
     * AGP の Variant API（`androidComponents.onVariants`）から Variant ごとのソースディレクトリを集める（GRD-12）。
     * AGP 9 の組み込み Kotlin では KGP の KotlinSourceSet にソースディレクトリが入らず、AGP の DSL からも読めないため。
     * AGP の API には依存せず、リフレクションで読む（ADR-063）。
     */
    private fun collectAndroidVariantSources() {
        if (androidVariantsHooked) return
        val components = project.extensions.findByName("androidComponents") ?: return
        androidVariantsHooked = true
        runCatching {
            val selector = components.javaClass.getMethod("selector").invoke(components)
            val all = selector.javaClass.getMethod("all").invoke(selector)
            val onVariants =
                components.javaClass.methods.first {
                    it.name == "onVariants" && it.parameterCount == 2 && it.parameterTypes[1] == Function1::class.java
                }
            val callback: (Any) -> Unit = { variant -> recordAndroidVariant(variant) }
            onVariants.invoke(components, all, callback)
        }.onFailure { e ->
            project.logger.warn("analysisCodeGen: Android の Variant のソースを読めなかった（${e.javaClass.simpleName}: ${e.message}）")
        }
    }

    private fun recordAndroidVariant(variant: Any) {
        val name = variant.javaClass.getMethod("getName").invoke(variant) as String
        val sources = variant.javaClass.getMethod("getSources").invoke(variant)

        // map の lambda はこのクラス（KGP の拡張を持つ）を捕まえない。捕まえると Configuration Cache に載らない（上流が cache を有効にしている場合）
        val generatedDir = generatedRoot.get().asFile

        fun staticDirs(getter: String): Provider<List<File>> {
            val flat = sources.javaClass.getMethod(getter).invoke(sources) ?: return project.provider { emptyList() }
            // AGP の版で Provider<List<Directory>> と Provider<List<Collection<Directory>>> のどちらも返るので、入れ子をたどって集める
            val static = flat.javaClass.getMethod("getStatic").invoke(flat) as Provider<*>
            return static.map { value -> flattenDirectories(value).filterNot { it.startsWith(generatedDir) }.distinct().sorted() }
        }
        androidVariantSources[name] = AndroidVariantSources(kotlin = staticDirs("getKotlin"), java = staticDirs("getJava"))
        registerGeneratedDirToVariant(name, sources)
    }

    /**
     * この Variant の生成ディレクトリを Variant API のソース（`variant.sources.kotlin`）にも登録する（GRD-14）。
     * 生成タスクは評価のあとに登録するので、タスクを渡す `addGeneratedSourceDirectory` は使えず、決まったパスを静的に足す。
     * 生成タスクと compile の順序は、Compilation の compile タスクの入力（[registerCompilationUnit]）が保つ。
     */
    private fun registerGeneratedDirToVariant(
        variantName: String,
        sources: Any,
    ) {
        // Kotlin の生成物は kotlin、Java の生成物（Hilt の hilt_aggregated_deps など）は java に足す。java に足さないと javac が生成物を
        // コンパイルせず、下流のモジュールが集約された Java のクラスを見つけられない（RW-DAG-B2）
        for ((getter, kind) in listOf("getKotlin" to "kotlin", "getJava" to "java")) {
            runCatching {
                val container = sources.javaClass.getMethod(getter).invoke(sources) ?: return@runCatching
                val dir = generatedRoot.get().asFile.resolve("${AnalysisCodegenNaming.compilationOutputDir(variantName)}/$kind")
                container.javaClass.getMethod("addStaticSourceDirectory", String::class.java).invoke(container, dir.absolutePath)
            }.onFailure { e ->
                project.logger.warn(
                    "analysisCodeGen: Variant '$variantName' のソースに生成ディレクトリ（$kind）を登録できなかった（${e.javaClass.simpleName}: ${e.message}）",
                )
            }
        }
    }

    /** Android の Compilation は Variant のソースをまとめて 1 つの SourceSet として渡す。 */
    private fun androidSourceSetModel(compilation: KotlinCompilation<*>): SourceSetModel? {
        if (compilation.platformType != KotlinPlatformType.androidJvm) return null
        val android = androidVariantSources[compilation.name] ?: return null
        val java = android.java.get()
        val kotlinDirs = android.kotlin.get() - java.toSet()
        return SourceSetModel(
            name = compilation.defaultSourceSet.name,
            platform = platformOf(compilation.defaultSourceSet, compilation),
            kotlinSourceRoots = kotlinDirs.map(::rel),
            javaSourceRoots = java.map(::rel),
            dependsOn = emptyList(),
            upstreamGeneratedRoots = emptyList(),
        )
    }

    private class AndroidVariantSources(
        val kotlin: Provider<List<File>>,
        val java: Provider<List<File>>,
    ) {
        val all: Provider<List<File>> = kotlin.zip(java) { k, j -> (k + j).distinct() }
    }

    /** リソースのディレクトリ（生成物のディレクトリは除く）。 */
    private fun resourceRoots(sourceSet: KotlinSourceSet): List<File> =
        (
            sourceSet.resources.srcDirs +
                javaSourceSets()
                    ?.findByName(sourceSet.name)
                    ?.resources
                    ?.srcDirs
                    .orEmpty()
        ).filterNot(::isGenerated).sorted()

    private fun kotlinRoots(sourceSet: KotlinSourceSet): List<File> =
        sourceSet.kotlin.srcDirs
            .filterNot(::isGenerated)
            .sorted()

    private fun javaRoots(sourceSet: KotlinSourceSet): List<File> =
        javaSourceSets()
            ?.findByName(sourceSet.name)
            ?.java
            ?.srcDirs
            ?.filterNot(::isGenerated)
            ?.sorted()
            .orEmpty()

    private fun javaSourceSets(): SourceSetContainer? =
        if (kotlin is KotlinMultiplatformExtension) null else project.extensions.findByType(SourceSetContainer::class.java)

    /** タスクの出力ディレクトリを、タスクへの依存つきの FileCollection にする（SourceSet に足すと下流のタスクが依存する）。 */
    private fun outputDir(
        outputRel: String,
        kind: String,
        task: TaskProvider<AnalysisCodegenTask>,
    ): FileCollection = project.files(generatedRoot.map { it.dir("$outputRel/$kind") }).builtBy(task)

    companion object {
        private fun flattenDirectories(value: Any?): List<File> =
            when (value) {
                is Directory -> listOf(value.asFile)
                is File -> listOf(value)
                is Iterable<*> -> value.flatMap(::flattenDirectories)
                else -> emptyList()
            }

        private const val ROOT_CONFIGURATION = "analysisCodeGen"

        /** 利用者が自分で適用する Kotlin の plugin。どれも無くて Kotlin が使えるなら AGP の組み込み Kotlin。 */
        private val KOTLIN_USER_PLUGIN_IDS =
            listOf("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.android", "org.jetbrains.kotlin.multiplatform")
        private val ARTIFACT_TYPE: Attribute<String> = Attribute.of("artifactType", String::class.java)

        /** プロジェクトに Kotlin の拡張（`kotlin { }`）があれば配線して返す。無ければ null。 */
        fun wireIfKotlin(
            project: Project,
            extension: AnalysisCodegenExtension,
        ): AnalysisCodegenKotlinWiring? {
            val kotlin = project.extensions.findByType(KotlinProjectExtension::class.java) ?: return null
            return AnalysisCodegenKotlinWiring(project, extension, AnalysisCodegenRuntime(project, extension)).also { it.wire(kotlin) }
        }
    }
}

/**
 * このリポジトリで作る jar か（エンジンなど。ビルドの別プロジェクト、または plugin と同じ group の公開物）。
 * それ以外（AA・IntelliJ・kotlin-stdlib など）は、座標が同じなら中身も同じ公開済みの jar（ADR-173）。
 */
private fun ResolvedArtifactResult.isOwnArtifact(): Boolean =
    when (val component = id.componentIdentifier) {
        is ProjectComponentIdentifier -> true
        is ModuleComponentIdentifier -> component.group == AnalysisCodegenRuntime.GROUP
        else -> true
    }
