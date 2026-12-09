package me.tbsten.analysis.code.gen.gradle

import kotlinx.serialization.json.Json
import me.tbsten.analysis.code.gen.model.AnalysisConfig
import me.tbsten.analysis.code.gen.model.DeferredSeverityModel
import me.tbsten.analysis.code.gen.model.KspBridgeConfig
import me.tbsten.analysis.code.gen.model.KspProcessingModeModel
import me.tbsten.analysis.code.gen.model.ProcessorModel
import me.tbsten.analysis.code.gen.model.ProjectModel
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.CompileClasspath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.workers.WorkerExecutor
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * 1 実行単位を処理するタスク（ADR-016）。名前は [AnalysisCodegenNaming] で決める。
 *
 * エンジンと AA は [runtimeClasspath] から Worker に読み込み、ビルドスクリプトの classpath には載せない（GRD-21）。
 * ProjectModel は実行時にタスクの入力だけから組み立てる（Configuration Cache のため Project を触らない。ADR-063）。
 */
@CacheableTask
public abstract class AnalysisCodegenTask : DefaultTask() {
    @get:Input
    public abstract val unitName: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val sources: ConfigurableFileCollection

    /** 上流の実行単位の生成物。自分の出力は含めない（GRD-03）。 */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val upstreamGenerated: ConfigurableFileCollection

    @get:CompileClasspath
    public abstract val compileClasspath: ConfigurableFileCollection

    /**
     * [compileClasspath] のうち、同じビルドの別プロジェクトの出力。入力には数えない（[compileClasspath] が入力）。エンジンが、変わったときに
     * 影響を受けるソースだけを再処理するために使う（ADR-075）。
     */
    @get:Internal
    public abstract val projectClasspath: ConfigurableFileCollection

    /** リソースのディレクトリ。Processor が外部入力として読むことがある（ADR-015、INC-12）。変わるとタスクを再実行し、エンジンが影響する出力だけを作り直す。 */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val resourceInputs: ConfigurableFileCollection

    /** コンパイラの追加引数。変わると再処理する（INC-10）。 */
    @get:Input
    public abstract val freeCompilerArgs: ListProperty<String>

    /**
     * コンパイルの jvmTarget（`17` など）。Processor が見る PlatformInfo の元になる。Room（XProcessing）は 9 以上のときだけ
     * `javax.annotation.processing.Generated` を生成物に付けるので、KSP2 と同じ値を渡さないと生成物が変わる（RW-ROM-B2、ADR-100）。
     */
    @get:Input
    @get:Optional
    public abstract val jvmTarget: Property<String>

    /** `--rerun-tasks`。増分キャッシュを使わず全件処理する（INC-01）。 */
    @get:Internal
    public abstract val rerunTasks: Property<Boolean>

    /** friend 依存（テストから main の internal を見る）。 */
    @get:CompileClasspath
    public abstract val friendPaths: ConfigurableFileCollection

    /** Processor の依存（実行単位の Configuration）。空ならタスクは NO-SOURCE（GRD-27）。 */
    @get:Classpath
    @get:SkipWhenEmpty
    public abstract val processorClasspath: ConfigurableFileCollection

    /**
     * analysis-code-gen-processing-engine と AA 一式（`analysisCodeGenRuntime`）の全部。Worker のクラスパスに使うだけで、入力には数えない。
     * 入力は [ownRuntimeClasspath]（自前の jar の中身）と [runtimeThirdPartyKey]（それ以外の座標）に分ける（ADR-173）。
     */
    @get:Internal
    public abstract val runtimeClasspath: ConfigurableFileCollection

    /**
     * [runtimeClasspath] のうち、このリポジトリで作る jar（エンジンなど。座標が同じでも中身が変わりうる）。
     * AA 一式の約 50 個を毎回 fingerprint していると、何も変わらない no-op でも UP-TO-DATE の判定が重い（PERF-08）。
     */
    @get:Classpath
    public abstract val ownRuntimeClasspath: ConfigurableFileCollection

    /**
     * [runtimeClasspath] のうち、公開済みの第三者の jar（AA・IntelliJ・kotlin-stdlib など）の `座標/ファイル名` の一覧。
     * 同じ座標なら中身は同じなので、jar の中身ではなく座標を入力にする。
     */
    @get:Input
    public abstract val runtimeThirdPartyKey: ListProperty<String>

    /**
     * KSP Bridge の実行時 JAR。KSP の Processor が [processorClasspath] にあるときだけ中身が入る（ADR-050）。
     * 判定は実行時の依存解決の結果で行い、KSP の Processor が無ければ Bridge を取得しない。
     */
    @get:Classpath
    public abstract val kspBridgeClasspath: ConfigurableFileCollection

    @get:Input
    public abstract val options: MapProperty<String, String>

    /**
     * SourceSet と Compilation の形（パスは [projectDirectory] からの相対）。クラスパスと Processor は実行時に埋める。
     * JSON で持つのは、入れ子の値をそのまま @Input にでき、Configuration Cache にも載せられるため（ADR-063）。
     */
    @get:Input
    public abstract val modelSkeleton: Property<String>

    @get:Input
    public abstract val analysisApiVersion: Property<String>

    @get:Input
    public abstract val maxRounds: Property<Int>

    @get:Input
    public abstract val unresolvedDeferred: Property<DeferredSeverity>

    @get:Input
    public abstract val kspProcessingMode: Property<KspProcessingMode>

    @get:Input
    public abstract val kspVersionCheck: Property<Boolean>

    /** KSP の Gradle プロパティ `ksp.incremental`（ADR-035）。 */
    @get:Input
    public abstract val kspIncremental: Property<Boolean>

    /** KSP の Gradle プロパティ `ksp.incremental.log`（ADR-035）。 */
    @get:Input
    public abstract val kspIncrementalLog: Property<Boolean>

    /** プロジェクトにある `ksp.` で始まる Gradle プロパティ（Bridge が読めないものを警告するため）。 */
    @get:Internal
    public abstract val kspProperties: MapProperty<String, String>

    @get:OutputDirectory
    public abstract val kotlinOutputDir: DirectoryProperty

    @get:OutputDirectory
    public abstract val javaOutputDir: DirectoryProperty

    @get:OutputDirectory
    public abstract val resourcesOutputDir: DirectoryProperty

    /** staging と増分キャッシュ。Build Cache には入れない（ADR-015）。 */
    @get:Internal
    public abstract val workDir: DirectoryProperty

    /** パスの基準（ProjectModel の rootDir）。絶対パスなのでキャッシュキーに入れない（GCC-04）。 */
    @get:Internal
    public abstract val projectDirectory: DirectoryProperty

    /**
     * JVM の Compilation で JDK の API（java.lang など）を解決するための JDK（GRD-08）。
     * キャッシュキーに入るのは JDK の版と vendor だけで、インストール先のパスは入らない。
     */
    @get:Nested
    @get:Optional
    public abstract val javaLauncher: Property<JavaLauncher>

    /** Processor の依存グラフ。直接の依存ごとに ProcessorModel を作るために使う。 */
    @get:Internal
    public abstract val processorGraph: Property<ResolvedComponentResult>

    /**
     * Processor の JAR と、それを出した component。ResolvedArtifactResult は Gradle 9.0 の構成キャッシュに載らないため、
     * 載る形（component の表示名とファイル）に写して持つ（GRD-24）。
     */
    @get:Internal
    public abstract val processorArtifacts: ListProperty<ProcessorArtifact>

    /** エンジンの ClassLoader を使い回す単位（ビルドのルートプロジェクトのディレクトリ）。 */
    @get:Internal
    public abstract val buildRootDirectory: DirectoryProperty

    @get:Internal
    public abstract val workerIsolation: Property<WorkerIsolation>

    @get:Internal
    public abstract val workerMaxHeapSize: Property<String>

    @get:Internal
    public abstract val workerJvmArgs: ListProperty<String>

    @get:Inject
    protected abstract val workerExecutor: WorkerExecutor

    @TaskAction
    public fun generate() {
        val root = projectDirectory.get().asFile
        val model = buildModel(root)
        val modelJson = MODEL_JSON.encodeToString(ProjectModel.serializer(), model)
        if (model.analysis.kspBridge != null) warnUnsupportedKspProperties()
        // 調べやすいよう、エンジンに渡したモデルを残す（ADR-063）
        val workRoot = workDir.get().asFile.apply { mkdirs() }
        val modelFile = workRoot.resolve("project-model.json").apply { writeText(modelJson) }
        // ⭐️ CLI-01・02 が Gradle と同じ入力で CLI を動かすための 1 行（ADR-040）。--info のときだけ出る
        logger.info("analysisCodeGen[${unitName.get()}]: model=${modelFile.absolutePath}")

        val queue =
            when (workerIsolation.get()) {
                // ClassLoader は Work Action が自分で借りる（EngineClassLoaderPool、CCH-04）。Gradle の隔離は実行ごとに作り直すので使わない
                WorkerIsolation.ClassLoader -> workerExecutor.noIsolation()
                WorkerIsolation.Process ->
                    workerExecutor.processIsolation { spec ->
                        spec.classpath.from(runtimeClasspath, kspBridgeClasspath)
                        workerMaxHeapSize.orNull?.let { spec.forkOptions.maxHeapSize = it }
                        // ⭐️ 利用者が GC を選んでいなければ Serial GC。G1 は -Xmx を領域の大きさに切り上げるので、上限の指定が効く値で見えない（ADR-085）
                        val args = workerJvmArgs.get()
                        if (args.none { it.startsWith("-XX:+Use") && it.endsWith("GC") }) spec.forkOptions.jvmArgs("-XX:+UseSerialGC")
                        spec.forkOptions.jvmArgs(args)
                    }
            }
        queue.submit(AnalysisCodegenWorkAction::class.java) { params ->
            params.modelFile.set(modelFile)
            params.unitName.set(unitName)
            // ksp.incremental=false のときは毎回全件処理する（ADR-035）。--rerun-tasks も全件（ADR-075）
            params.forceFull.set(rerunTasks.getOrElse(false) || !kspIncremental.get())
            params.isolation.set(workerIsolation.get().name)
            params.engineClasspath.from(runtimeClasspath, kspBridgeClasspath)
            params.buildRoot.set(buildRootDirectory.get().asFile.absolutePath)
        }
    }

    /** Bridge が読む KSP のプロパティ以外は、効かないことを知らせる（ADR-035）。 */
    private fun warnUnsupportedKspProperties() {
        val unsupported =
            kspProperties
                .get()
                .keys
                .filter { it !in KSP_PROPERTIES_READ && it !in KSP_PROPERTIES_IGNORED }
                .sorted()
        for (key in unsupported) {
            logger.warn("analysisCodeGen: Gradle プロパティ '$key'（KSP の設定）は Bridge には対応が無いので無視する")
        }
    }

    private fun buildModel(root: File): ProjectModel {
        val skeleton = MODEL_JSON.decodeFromString(ProjectModel.serializer(), modelSkeleton.get())

        fun rel(file: File): String = file.relativeToOrSelf(root).invariantSeparatorsPath

        fun existing(paths: List<String>): List<String> = paths.filter { root.resolve(it).isDirectory }

        val processors = processorModels(::rel)
        val hasKsp = processorClasspath.files.any { it.hasService(KSP_PROVIDER_SERVICE) }
        return skeleton.copy(
            rootDir = root.absolutePath,
            sourceSets =
                skeleton.sourceSets.map {
                    it.copy(
                        kotlinSourceRoots = existing(it.kotlinSourceRoots),
                        javaSourceRoots = existing(it.javaSourceRoots),
                    )
                },
            compilations =
                skeleton.compilations.map {
                    val projectFiles = projectClasspath.files
                    it.copy(
                        classpath = compileClasspath.files.filter(File::exists).map(::rel),
                        projectClasspath = compileClasspath.files.filter { f -> f.exists() && f in projectFiles }.map(::rel),
                        compilerOptions =
                            it.compilerOptions.copy(
                                freeArgs = freeCompilerArgs.getOrElse(emptyList()),
                                jvmTarget = jvmTarget.orNull,
                            ),
                        friendPaths = friendPaths.files.filter(File::exists).map(::rel),
                        jdkHome =
                            javaLauncher.orNull
                                ?.metadata
                                ?.installationPath
                                ?.asFile
                                ?.absolutePath,
                    )
                },
            units = skeleton.units.map { it.copy(processors = processors, options = options.get().toSortedMap()) },
            analysis =
                AnalysisConfig(
                    analysisApiVersion = analysisApiVersion.get(),
                    maxRounds = maxRounds.get(),
                    unresolvedDeferred =
                        when (unresolvedDeferred.get()) {
                            DeferredSeverity.Error -> DeferredSeverityModel.Error
                            DeferredSeverity.Warning -> DeferredSeverityModel.Warning
                        },
                    kspBridge =
                        if (hasKsp) {
                            KspBridgeConfig(
                                processingMode =
                                    when (kspProcessingMode.get()) {
                                        KspProcessingMode.Compatible -> KspProcessingModeModel.Compatible
                                        KspProcessingMode.SourceSet -> KspProcessingModeModel.SourceSet
                                    },
                                kspVersionCheck = kspVersionCheck.get(),
                                incremental = kspIncremental.get(),
                                incrementalLog = kspIncrementalLog.get(),
                            )
                        } else {
                            null
                        },
                ),
        )
    }

    /**
     * 直接の依存 1 つを 1 つの ProcessorModel にし、その推移的な依存を classpath に入れる。
     * 依存の JAR（kotlin-stdlib など）を別の component にすると、Provider の無い component として警告されるため（API-14）。
     */
    private fun processorModels(rel: (File) -> String): List<ProcessorModel> {
        val artifacts = processorArtifacts.get().groupBy({ it.component }, { it.file })
        return processorGraph
            .get()
            .dependencies
            .filterIsInstance<ResolvedDependencyResult>()
            .map { it.selected }
            .distinctBy { it.id }
            .map { component ->
                val closure = linkedSetOf<ComponentIdentifier>()

                fun visit(c: ResolvedComponentResult) {
                    if (!closure.add(c.id)) return
                    c.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { visit(it.selected) }
                }
                visit(component)
                ProcessorModel(
                    component = component.id.coordinates(),
                    classpath = closure.flatMap { artifacts[it.displayName].orEmpty() }.distinct().map(rel),
                )
            }
    }

    internal companion object {
        val MODEL_JSON: Json =
            Json {
                prettyPrint = true
                encodeDefaults = true
            }

        /** Bridge が読む KSP のプロパティ。 */
        val KSP_PROPERTIES_READ: Set<String> = setOf("ksp.incremental", "ksp.incremental.log")

        /**
         * Bridge では意味を持たない（読んでも何も変わらない）が、警告するほどでもない KSP のプロパティ。
         * `ksp.experimental.metadata.own.sources.only` の移行先は SourceSet モード + `processingScope.own()`（BKMP-04）。
         */
        val KSP_PROPERTIES_IGNORED: Set<String> =
            setOf(
                "ksp.useKSP2",
                "ksp.incremental.intermodule",
                "ksp.allow.all.target.configuration",
                "ksp.experimental.metadata.own.sources.only",
                "ksp.project.isolation.enabled",
            )

        const val KSP_PROVIDER_SERVICE: String = "META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider"

        fun ComponentIdentifier.coordinates(): String =
            when (this) {
                is ModuleComponentIdentifier -> "$group:$module:$version"
                is ProjectComponentIdentifier -> "project($projectPath)"
                else -> displayName
            }

        fun File.hasService(entry: String): Boolean =
            when {
                isDirectory -> resolve(entry).isFile
                isFile && name.endsWith(".jar") -> runCatching { ZipFile(this).use { it.getEntry(entry) != null } }.getOrDefault(false)
                else -> false
            }
    }
}

/** Processor の JAR 1 つ。[component] は `ComponentIdentifier.displayName`（構成キャッシュに載せるため文字列にする。GRD-24）。 */
public data class ProcessorArtifact(val component: String, val file: File) : java.io.Serializable

/** タスク名・出力ディレクトリの命名規則（ADR-016、ADR-049、KMP-23）。 */
public object AnalysisCodegenNaming {
    private const val PREFIX = "analysisCodeGen"

    /** `commonMain` → `analysisCodeGenCommonMainSourceSet`。 */
    public fun sourceSetTaskName(sourceSetName: String): String = PREFIX + sourceSetName.capitalized() + "SourceSet"

    /** (`jvm`, `main`) → `analysisCodeGenJvmMainCompilation`。kotlin("jvm") の target 名は空文字。 */
    public fun compilationTaskName(
        targetName: String,
        compilationName: String,
    ): String = PREFIX + compilationUnitName(targetName, compilationName).capitalized() + "Compilation"

    /** (`jvm`, `main`) → `jvmMain`。 */
    public fun compilationUnitName(
        targetName: String,
        compilationName: String,
    ): String = if (targetName.isEmpty()) compilationName else targetName + compilationName.capitalized()

    /** `commonMain` → `analysisCodeGenCommonMainSourceSet`（Configuration 名。タスク名と同じ形）。 */
    public fun sourceSetConfigurationName(sourceSetName: String): String = sourceSetTaskName(sourceSetName)

    /** (`jvm`, `main`) → `analysisCodeGenJvmMainCompilation`。 */
    public fun compilationConfigurationName(
        targetName: String,
        compilationName: String,
    ): String = compilationTaskName(targetName, compilationName)

    /** `build/generated/analysisCodeGen` からの相対パス（`commonMain`）。 */
    public fun sourceSetOutputDir(sourceSetName: String): String = sourceSetName

    /** `build/generated/analysisCodeGen` からの相対パス（`compilations/jvmMain`）。 */
    public fun compilationOutputDir(unitName: String): String = "compilations/$unitName"

    private fun String.capitalized(): String = replaceFirstChar { it.uppercaseChar() }
}
