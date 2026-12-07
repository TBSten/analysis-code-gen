/*
 * Copyright 2022 Google LLC
 * Copyright 2010-2022 JetBrains s.r.o. and Kotlin Programming Language contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/main/kotlin/com/google/devtools/ksp/impl/KotlinSymbolProcessing.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: ktlint で整形。ビルドをまたいで保つための巻き戻し（resetToBase、ADR-140）を足した。AA 環境の構築（createAASession・registerProjectServices）、全ファイルの準備（prepareAllKSFiles）、生成物の差分反映（prepareNewKSFiles・dropCaches）だけを取り出した。KSPConfig の代わりに ProjectModel から SourceSet ごとの KaSourceModule と dependsOn を組む（ADR-009）。KS* の生成・ラウンドループ・増分は除いた（processing-engine 側）。AA 2.4 で要る KotlinPackageProviderMerger の登録を足した。寿命 Token を常にアクセスできるもの（KSP2）から analyze の中に限るもの（AnalysisScopeLifetimeToken）に替えた（ADR-081）。持ち越す前に派生物を手放す shrinkForIdle（StubSlimmer・LibraryStateTrimmer）を足した（ADR-153）。
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER", "UnstableApiUsage")

package me.tbsten.analysis.code.gen.analysis

import com.intellij.core.CoreApplicationEnvironment
import com.intellij.diagnostic.PluginException
import com.intellij.diagnostic.PluginProblemReporter
import com.intellij.mock.MockProject
import com.intellij.openapi.roots.PackageIndex
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiTreeChangeAdapter
import com.intellij.psi.PsiTreeChangeListener
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.search.GlobalSearchScope
import me.tbsten.analysis.code.gen.model.CompilationModel
import me.tbsten.analysis.code.gen.model.PlatformKind
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.model.SourceSetModel
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.fir.utils.KaFirCacheCleaner
import org.jetbrains.kotlin.analysis.api.platform.KotlinMessageBusProvider
import org.jetbrains.kotlin.analysis.api.platform.KotlinPlatformSettings
import org.jetbrains.kotlin.analysis.api.platform.KotlinProjectMessageBusProvider
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinAnnotationsResolverFactory
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinCompositeDeclarationProvider
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDeclarationProvider
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDeclarationProviderFactory
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDeclarationProviderMerger
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDirectInheritorsProvider
import org.jetbrains.kotlin.analysis.api.platform.lifetime.KotlinLifetimeTokenFactory
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationTrackerFactory
import org.jetbrains.kotlin.analysis.api.platform.modification.publishGlobalSourceModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.packages.KotlinCompositePackageProvider
import org.jetbrains.kotlin.analysis.api.platform.packages.KotlinPackagePartProviderFactory
import org.jetbrains.kotlin.analysis.api.platform.packages.KotlinPackageProvider
import org.jetbrains.kotlin.analysis.api.platform.packages.KotlinPackageProviderFactory
import org.jetbrains.kotlin.analysis.api.platform.packages.KotlinPackageProviderMerger
import org.jetbrains.kotlin.analysis.api.platform.permissions.KotlinAnalysisPermissionOptions
import org.jetbrains.kotlin.analysis.api.platform.resolution.KaResolutionActivityTracker
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.api.resolve.extensions.KaResolveExtensionProvider
import org.jetbrains.kotlin.analysis.api.standalone.KotlinStaticPackagePartProviderFactory
import org.jetbrains.kotlin.analysis.api.standalone.base.KotlinStandalonePlatformSettings
import org.jetbrains.kotlin.analysis.api.standalone.base.declarations.KotlinStandaloneAnnotationsResolverFactory
import org.jetbrains.kotlin.analysis.api.standalone.base.declarations.KotlinStandaloneDeclarationProvider
import org.jetbrains.kotlin.analysis.api.standalone.base.declarations.KotlinStandaloneDeclarationProviderMerger
import org.jetbrains.kotlin.analysis.api.standalone.base.modification.KotlinStandaloneModificationTrackerFactory
import org.jetbrains.kotlin.analysis.api.standalone.base.permissions.KotlinStandaloneAnalysisPermissionOptions
import org.jetbrains.kotlin.analysis.api.standalone.base.projectStructure.FirStandaloneServiceRegistrar
import org.jetbrains.kotlin.analysis.api.standalone.base.projectStructure.StandaloneProjectFactory
import org.jetbrains.kotlin.analysis.low.level.api.fir.lazy.resolve.LLFirResolutionActivityTracker
import org.jetbrains.kotlin.analysis.low.level.api.fir.providers.LLSealedInheritorsProvider
import org.jetbrains.kotlin.analysis.project.structure.builder.KaModuleContainerBuilder
import org.jetbrains.kotlin.analysis.project.structure.impl.KotlinStandaloneProjectStructureProvider
import org.jetbrains.kotlin.cli.jvm.compiler.CliMetadataFinderFactory
import org.jetbrains.kotlin.cli.jvm.compiler.CliVirtualFileFinderFactory
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreProjectEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.setupIdeaStandaloneExecution
import org.jetbrains.kotlin.cli.jvm.index.JvmDependenciesDynamicCompoundIndex
import org.jetbrains.kotlin.config.AnalysisFlags
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.JvmTarget
import org.jetbrains.kotlin.config.LanguageFeature
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.config.LanguageVersionSettings
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl
import org.jetbrains.kotlin.fir.declarations.SealedClassInheritorsProvider
import org.jetbrains.kotlin.load.kotlin.MetadataFinderFactory
import org.jetbrains.kotlin.load.kotlin.PackagePartProvider
import org.jetbrains.kotlin.load.kotlin.VirtualFileFinderFactory
import org.jetbrains.kotlin.platform.CommonPlatforms
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.js.JsPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.platform.konan.NativePlatforms
import org.jetbrains.kotlin.platform.wasm.WasmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Path

/** ディスク上の Kotlin ソース 1 ファイルの変化（[AaSession.updateSources] に渡す）。[module] は SourceSet 名。 */
internal class SourceChange(
    val module: String,
    val path: Path,
    val kind: Kind,
) {
    enum class Kind { Added, Modified, Removed }
}

/**
 * 1 実行単位の AA Standalone のセッション（KSP2 の createAASession 相当）。
 *
 * - 1 SourceSet = 1 [KaSourceModule]、dependsOn は `addDependsOnDependency`（ADR-009）
 * - ライブラリ（Compilation の classpath）・friend・JDK はそれぞれ 1 つの [KaLibraryModule] にし、全 SourceSet から参照する
 * - 生成物は [addFiles] で content scope と宣言 / パッケージの provider に足し、ソースのキャッシュだけを無効化する（ADR-010）
 */
internal class AaSession private constructor(
    private val lease: KotlinCoreProjectEnvironmentManager.Lease,
    val sourceModules: Map<String, KaSourceModule>,
    val libraryModules: List<KaLibraryModule>,
    private val javaFileManager: IncrementalJavaFileManager?,
) {
    val project: MockProject get() = lease.environment.project
    private val psiManager = PsiManager.getInstance(project)

    /** モジュールごとの現在の Kotlin / Java ファイル（初期のソース + これまでに足したファイル）。 */
    val kotlinFiles: Map<String, MutableList<KtFile>> =
        sourceModules.mapValues { (_, m) ->
            m.psiRoots.filterIsInstance<KtFile>().toMutableList()
        }
    val javaFiles: Map<String, MutableList<PsiJavaFile>> =
        sourceModules.mapValues { (_, m) -> m.psiRoots.filterIsInstance<PsiJavaFile>().toMutableList() }

    private var closed = false
    private val slimmer = StubSlimmer()
    private val compactor = StubCompactor()

    /** スタブ木を直列化して手放し、宣言の索引からソースの分を外している間は true（[restoreAfterIdle] で戻す。ADR-156）。 */
    private var stubsCompacted = false

    /** 組み込み型だけの provider の数（宣言の索引でソースの分だけを外し・足し直す境目）。 */
    private var builtinDeclarationProviders = 0

    /** [addFiles] で足したファイル 1 回ぶん（巻き戻すときに外す）。 */
    private class Added(
        val module: String,
        val virtualFiles: List<VirtualFile>,
        val ktFiles: List<KtFile>,
        val javaFiles: List<PsiJavaFile>,
    )

    private val added = mutableListOf<Added>()
    private var baseDeclarationProviders = 0
    private var basePackageProviders = 0

    /**
     * Java の生成物を足したか。足した Java の索引は [IncrementalJavaFileManager.reset] で外してから巻き戻す（ADR-140・151）。
     * 外せなかったとき（Kotlin の版で内部の形が違う）は、そのセッションは使い回さない。
     */
    var addedJavaFiles = false
        private set

    private fun prepareAllFiles() {
        val ktFiles = kotlinFiles.values.flatten()
        // ⭐️ 組み込み型の索引はソースと別の provider にする。ソースの索引だけを外して作り直せるように（ADR-156）
        declarationFactory().update(emptyList())
        builtinDeclarationProviders = declarationFactory().size
        declarationFactory().update(ktFiles)
        packageFactory().update(ktFiles)
        javaFileManager?.initialize(sourceModules.values.toList() + libraryModules, javaFiles.values.flatten().toSet())
        baseDeclarationProviders = declarationFactory().size
        basePackageProviders = packageFactory().size
    }

    /**
     * [addFiles] で足した生成物をすべて外し、最初のソースだけの状態に戻す（ビルドをまたいで環境を保つとき。ADR-140）。
     * ライブラリのキャッシュ（jar の索引・klib の読み込み）は残し、ソースの解決結果だけを捨てる。Java の生成物の索引を外せなかったときは false。
     */
    fun resetToBase(): Boolean {
        check(!closed) { "閉じたセッションは巻き戻せない" }
        // ⭐️ Java の生成物は、root の索引・クラス名のキャッシュを先に戻す。戻せないなら、セッションは使い回さない
        if (addedJavaFiles) {
            if (javaFileManager?.reset() != true) return false
            addedJavaFiles = false
        }
        IntelliJManager.maybeRunInWriteAction {
            val fileManager = PsiManagerEx.getInstanceEx(project).fileManager
            for (a in added) {
                (sourceModules.getValue(a.module).contentScope as IncrementalGlobalSearchScope).removeAll(a.virtualFiles)
                val kotlin = kotlinFiles.getValue(a.module)
                kotlin.removeAll { f -> a.ktFiles.any { it === f } }
                javaFiles.getValue(a.module).removeAll { f -> a.javaFiles.any { it === f } }
                // ⭐️ 巻き戻した生成物の PSI を Processor が持ち続けても、使われたとき原因が分かる例外にする（LIF-03）
                StaleFileTombstone.bury(a.ktFiles + a.javaFiles, StaleFileTombstone.Reason.FileReplaced)
                // ⭐️ 次のビルドで同じパスに別の中身が書かれても読み直せるよう、PSI の記憶を外す
                a.virtualFiles.forEach { fileManager.setViewProvider(it, null) }
            }
            added.clear()
            declarationFactory().truncate(baseDeclarationProviders)
            packageFactory().truncate(basePackageProviders)
        }
        dropCaches()
        return true
    }

    /**
     * アイドルで持ち越す前に、使い回しに要らないか、作り直しが安くて大きい分を手放す（MEM-03、ADR-153）。[resetToBase] のあとに呼ぶ。
     * 手放すのは派生物だけ（PSI の同一性（AST を読み込んでいないファイルだけ）・文字列の複製・ライブラリの宣言の ProtoBuf の写し）で、次に要れば自動で作り直される。
     * IntelliJ・AA の内部のフィールドに触るので、見つからない版では何もしない（メモリが減らないだけで、解析結果は変わらない）。
     */
    fun shrinkForIdle() {
        check(!closed) { "閉じたセッションは縮められない" }
        val files = kotlinFiles.values.flatten()
        compactStubs(files)
        slimmer.slim(files)
        LibraryStateTrimmer.trim(project)
    }

    /**
     * ソースのスタブ木を直列化して手放し、宣言の索引（スタブの PSI を強く持つ）からソースの分を外す（ADR-156）。
     * 手放せたファイルがあるときだけ索引を外す。次に使うとき [restoreAfterIdle] で、全ファイルから索引を作り直す。
     */
    private fun compactStubs(files: List<KtFile>) {
        val n = compactor.compact(files)
        if (n == 0) return
        // ⭐️ 木を手放した時点で印を付ける。以降のどこで失敗しても、次に借りるとき戻す（戻せなければ作り直す）
        stubsCompacted = true
        IntelliJManager.maybeRunInWriteAction { declarationFactory().truncate(builtinDeclarationProviders) }
    }

    /**
     * [shrinkForIdle] で手放したスタブ木を戻し、宣言の索引を作り直す。持ち越したセッションを借りたら、[updateSources] や使う前に呼ぶ（ADR-156）。
     * 手放していなければ何もしない。例外になったら環境は壊れているので、呼び出し側が閉じて作り直す。
     */
    fun restoreAfterIdle() {
        check(!closed) { "閉じたセッションは戻せない" }
        if (!stubsCompacted) return
        val files = kotlinFiles.values.flatten()
        IntelliJManager.maybeRunInWriteAction {
            compactor.restore(files)
            declarationFactory().update(files)
            baseDeclarationProviders = declarationFactory().size
        }
        stubsCompacted = false
    }

    /** 環境の中でソースを更新した回数。増えるほど provider が重なるので、上限を超えたら作り直す（ADR-143）。 */
    var updateCount = 0
        private set

    /**
     * ディスク上で変わった Kotlin のソースを、セッションを作り直さずに反映する（ADR-143）。最初のソースだけの状態（[resetToBase] のあと）で呼ぶ。
     *
     * - 変更・削除したファイルは、content scope と、いまある宣言 / パッケージの provider から外す
     * - 変更・追加したファイルの新しい中身は、PSI を作り直して別の provider として足す
     * - 変わっていないファイルの PSI と索引はそのまま使う（索引づくりが全件の約 3 割を占めるので、ここを省くのが目的）
     *
     * 反映できないとき（Java の変更・巻き戻せない状態）は false を返し、何も変えない。途中で例外になったら環境は壊れているので、呼び出し側が閉じる。
     */
    fun updateSources(changes: List<SourceChange>): Boolean {
        check(!closed) { "閉じたセッションは更新できない" }
        if (addedJavaFiles || added.isNotEmpty()) return false
        if (changes.any { it.module !in sourceModules }) return false
        // ⭐️ 手を付ける前に確かめる。環境にあるはずの変更・削除の対象が無いなら、状態がずれているので作り直す
        val existing = kotlinFiles.mapValues { (_, files) -> files.associateBy { it.virtualFilePath } }

        fun SourceChange.key() = path.toFile().invariantSeparatorsPath
        for (change in changes) {
            val known = existing.getValue(change.module).containsKey(change.key())
            if (change.kind == SourceChange.Kind.Added && known) return false
            if (change.kind != SourceChange.Kind.Added && !known) return false
        }
        val fs = StandardFileSystems.local()
        IntelliJManager.maybeRunInWriteAction {
            val fileManager = PsiManagerEx.getInstanceEx(project).fileManager
            val dropped = mutableListOf<String>()
            val upserted = mutableMapOf<String, MutableList<Path>>()
            for (change in changes) {
                if (change.kind != SourceChange.Kind.Added) {
                    val old = existing.getValue(change.module).getValue(change.key())
                    (sourceModules.getValue(change.module).contentScope as IncrementalGlobalSearchScope).removeAll(listOf(old.virtualFile))
                    kotlinFiles.getValue(change.module).removeAll { it === old }
                    compactor.forget(old)
                    // ⭐️ 環境から外した古い KtFile は、project が生きていても黙って解析されないよう墓標にする（LIF-03）
                    StaleFileTombstone.bury(listOf(old), StaleFileTombstone.Reason.FileReplaced)
                    // ⭐️ 同じパスに別の中身が書かれても読み直せるよう、PSI の記憶を外す（resetToBase と同じ）
                    fileManager.setViewProvider(old.virtualFile, null)
                    dropped += change.key()
                }
                if (change.kind != SourceChange.Kind.Removed) upserted.getOrPut(change.module) { mutableListOf() }.add(change.path)
            }
            declarationFactory().exclude(dropped)
            val newKtFiles = mutableListOf<KtFile>()
            for ((module, paths) in upserted) {
                val scope = sourceModules.getValue(module).contentScope as IncrementalGlobalSearchScope
                val files = kotlinFiles.getValue(module)
                for (path in paths) {
                    val vFile = fs.refreshAndFindFileByPath(path.toString()) ?: error("ファイルが VFS に見つからない: $path")
                    val ktFile = psiManager.findFile(vFile) as? KtFile ?: error("Kotlin の PSI を作れない: $path")
                    scope.addAll(listOf(vFile))
                    files += ktFile
                    newKtFiles += ktFile
                }
            }
            if (newKtFiles.isNotEmpty()) declarationFactory().update(newKtFiles)
            packageFactory().replaceSources(kotlinFiles.values.flatten())
            baseDeclarationProviders = declarationFactory().size
            basePackageProviders = packageFactory().size
        }
        updateCount++
        dropCaches()
        return true
    }

    /** ソースのキャッシュを捨てる。ライブラリのキャッシュは残す（ADR-010 決定 1）。 */
    fun dropCaches() {
        IntelliJManager.maybeRunInWriteAction {
            project.publishGlobalSourceModuleStateModificationEvent()
            psiManager.dropPsiCaches()
        }
    }

    /**
     * ディスク上のファイルを [moduleName] のモジュールに足す（KSP2 の prepareNewKSFiles）。
     * 呼ぶ前に [dropCaches] を済ませておく。
     */
    fun addFiles(
        moduleName: String,
        paths: Collection<Path>,
    ): Pair<List<KtFile>, List<PsiJavaFile>> {
        val module = sourceModules.getValue(moduleName)
        val fs = StandardFileSystems.local()
        val psiFiles =
            paths.map { path ->
                val vFile = fs.refreshAndFindFileByPath(path.toString()) ?: error("ファイルが VFS に見つからない: $path")
                psiManager.findFile(vFile) ?: error("PSI を作れない: $path")
            }
        val ktFiles = psiFiles.filterIsInstance<KtFile>()
        val newJavaFiles = if (javaFileManager != null) psiFiles.filterIsInstance<PsiJavaFile>() else emptyList()

        // Add new files to content scope.
        val contentScope = module.contentScope as IncrementalGlobalSearchScope
        contentScope.addAll(ktFiles.map { it.virtualFile })
        contentScope.addAll(newJavaFiles.map { it.virtualFile })

        // Update Kotlin providers for newly generated source files.
        declarationFactory().update(ktFiles)
        packageFactory().update(ktFiles)

        // Update Java providers for newly generated source files.
        javaFileManager?.add(newJavaFiles.toSet())

        kotlinFiles.getValue(moduleName) += ktFiles
        javaFiles.getValue(moduleName) += newJavaFiles
        added += Added(moduleName, psiFiles.map { it.virtualFile }, ktFiles, newJavaFiles)
        if (newJavaFiles.isNotEmpty()) addedJavaFiles = true
        return ktFiles to newJavaFiles
    }

    fun close() {
        if (closed) return
        closed = true
        val files: List<PsiFile> = kotlinFiles.values.flatten() + javaFiles.values.flatten()
        try {
            KotlinCoreProjectEnvironmentManager.close(lease)
        } finally {
            // ⭐️ 閉じた環境の KtFile を次のビルドで使うと、ファイル名つきの例外になる（LIF-03）
            StaleFileTombstone.bury(files, StaleFileTombstone.Reason.EnvironmentClosed)
        }
    }

    private fun declarationFactory() =
        project.getService(KotlinDeclarationProviderFactory::class.java) as IncrementalKotlinDeclarationProviderFactory

    private fun packageFactory() = project.getService(KotlinPackageProviderFactory::class.java) as IncrementalKotlinPackageProviderFactory

    companion object {
        init {
            // We depend on swing (indirectly through PSI or something), so we want to declare headless mode,
            // to avoid accidentally starting the UI thread. But, don't set it if it was set externally.
            if (System.getProperty("java.awt.headless") == null) {
                System.setProperty("java.awt.headless", "true")
            }
            setupIdeaStandaloneExecution()
        }

        /** [extraFiles] は SourceSet 名ごとに足すファイル（ラウンドの生成物を作り直した環境に入れ直すとき）。 */
        fun create(
            model: ProjectModel,
            unitName: String,
            extraFiles: Map<String, List<Path>> = emptyMap(),
        ): AaSession {
            val lease = KotlinCoreProjectEnvironmentManager.open()
            try {
                return createAASession(lease, ModelView(model, unitName)).also { session ->
                    session.prepareAllFiles()
                    extraFiles.forEach { (module, paths) -> if (paths.isNotEmpty()) session.addFiles(module, paths) }
                }
            } catch (e: Throwable) {
                try {
                    KotlinCoreProjectEnvironmentManager.close(lease)
                } catch (suppressed: Throwable) {
                    e.addSuppressed(suppressed)
                }
                throw e
            }
        }

        private fun createAASession(
            lease: KotlinCoreProjectEnvironmentManager.Lease,
            view: ModelView,
        ): AaSession {
            val kotlinCoreProjectEnvironment = lease.environment
            val project: MockProject = kotlinCoreProjectEnvironment.project

            CoreApplicationEnvironment.registerExtensionPoint(
                project.extensionArea,
                KaResolveExtensionProvider.EP_NAME.name,
                KaResolveExtensionProvider::class.java,
            )

            val compilation = view.compilation
            val compilationPlatform = compilation.platform.toTargetPlatform(compilation.compilerOptions.jvmTarget)
            val isJvm = compilation.platform == PlatformKind.Jvm || compilation.platform == PlatformKind.Android
            val languageVersionSettings = view.languageVersionSettings()
            val sourceModules = linkedMapOf<String, KaSourceModule>()
            val libraryModules = mutableListOf<KaLibraryModule>()

            // replaces buildKtModuleProviderByCompilerConfiguration(compilerConfiguration)
            // AA 2.4.21 では KtModuleProviderBuilder が KaModuleContainerBuilder になり、Provider は別に作る
            val moduleContainer =
                KaModuleContainerBuilder(kotlinCoreProjectEnvironment.environment, project)
                    .apply {
                        val environment = kotlinCoreProjectEnvironment.environment
                        // KGP の friendPaths は classpath にも含まれる。friend を Libraries 側にも入れると、同じクラスが
                        // 先に Libraries（friend ではない）から見つかり、internal が見えなくなる。friend は Friends 側だけに置く
                        val friendRoots = compilation.friendPaths.map(view::resolve)
                        val friendRootSet = friendRoots.toSet()
                        val libraries =
                            LibraryModuleBuilder(environment, project)
                                .apply {
                                    platform = compilationPlatform
                                    addBinaryRoots(compilation.classpath.map(view::resolve).filter { it !in friendRootSet })
                                    libraryName = "Libraries for ${compilation.name}"
                                }.build()
                        val friends =
                            LibraryModuleBuilder(environment, project)
                                .apply {
                                    platform = compilationPlatform
                                    addBinaryRoots(friendRoots)
                                    libraryName = "Friends of ${compilation.name}"
                                }.build()
                        val jdk =
                            compilation.jdkHome?.takeIf { isJvm }?.let { jdkHome ->
                                SdkModuleBuilder(environment, project)
                                    .apply {
                                        platform = compilationPlatform
                                        addBinaryRootsFromJdkHome(view.resolve(jdkHome), isJre = false)
                                        libraryName = "JDK for ${compilation.name}"
                                    }.build()
                            }
                        libraryModules += listOfNotNull(libraries, friends, jdk)

                        // dependsOn の上流から順に作る（下流が上流の KaSourceModule を参照するため）
                        for (sourceSet in view.sourceSetsInDependencyOrder) {
                            val module =
                                SourceModuleBuilder(environment, project)
                                    .apply {
                                        this.languageVersionSettings = languageVersionSettings
                                        platform = sourceSet.platform.toTargetPlatform(compilation.compilerOptions.jvmTarget)
                                        moduleName = sourceSet.name
                                        addRegularDependency(libraries)
                                        addFriendDependency(friends)
                                        // JVM の Compilation では、commonMain のソースも JDK を見る。KSP2 は commonMain と jvmMain を合わせた
                                        // 1 つの JVM モジュールとして解析する（KotlinSymbolProcessing の buildKspSourceModule、ADR-087・107）
                                        if (jdk != null) addRegularDependency(jdk)
                                        sourceSet.dependsOn.forEach { addDependsOnDependency(sourceModules.getValue(it)) }
                                        sourceSet.friendOf.forEach { addFriendDependency(sourceModules.getValue(it)) }
                                        addSourceRoots(view.sourceRoots(sourceSet, includeJava = isJvm))
                                    }.build()
                            sourceModules[sourceSet.name] = module
                            addModule(module)
                        }

                        this.platform = compilationPlatform
                    }.build()
            val projectStructureProvider = KotlinStandaloneProjectStructureProvider(compilationPlatform, project, moduleContainer)

            // register services and build session
            val modules = projectStructureProvider.allModules
            val allSourceFiles = projectStructureProvider.allSourceFiles
            StandaloneProjectFactory.registerServicesForProjectEnvironment(
                kotlinCoreProjectEnvironment,
                projectStructureProvider,
            )
            val ktFiles = allSourceFiles.filterIsInstance<KtFile>()
            val libraryRoots = StandaloneProjectFactory.getAllBinaryRoots(modules, kotlinCoreProjectEnvironment.environment)
            val createPackagePartProvider = StandaloneProjectFactory.createPackagePartsProvider(libraryRoots)

            kotlinCoreProjectEnvironment.registerApplicationServices(
                org.jetbrains.kotlin.analysis.api.permissions.KaAnalysisPermissionRegistry::class.java,
                org.jetbrains.kotlin.analysis.api.impl.base.permissions.KaBaseAnalysisPermissionRegistry::class.java,
            )
            kotlinCoreProjectEnvironment.registerApplicationServices(
                KotlinAnalysisPermissionOptions::class.java,
                KotlinStandaloneAnalysisPermissionOptions::class.java,
            )
            kotlinCoreProjectEnvironment.registerApplicationServices(
                KaResolutionActivityTracker::class.java,
                LLFirResolutionActivityTracker::class.java,
            )
            kotlinCoreProjectEnvironment.registerApplicationServices(
                PluginProblemReporter::class.java,
                NoopPluginProblemReporter::class.java,
            )

            val javaFileManager =
                registerProjectServices(
                    kotlinCoreProjectEnvironment,
                    ktFiles,
                    createPackagePartProvider,
                    libraryRoots.map { it.file }.distinct(),
                    isJvm,
                )

            CoreApplicationEnvironment.registerExtensionPoint(
                project.extensionArea,
                PsiTreeChangeListener.EP.name,
                PsiTreeChangeAdapter::class.java,
            )
            return AaSession(lease, sourceModules, libraryModules, javaFileManager)
        }

        private fun <T> KotlinCoreProjectEnvironment.registerApplicationServices(
            serviceInterface: Class<T>,
            serviceImplementation: Class<out T>,
        ) {
            val application = environment.application
            if (application.getServiceIfCreated(serviceInterface) == null) {
                KotlinCoreEnvironment.underApplicationLock {
                    if (application.getServiceIfCreated(serviceInterface) == null) {
                        application.registerService(serviceInterface, serviceImplementation)
                    }
                }
            }
        }

        // TODO: org.jetbrains.kotlin.analysis.providers.impl.KotlinStatic*
        private fun registerProjectServices(
            kotlinCoreProjectEnvironment: KotlinCoreProjectEnvironment,
            ktFiles: List<KtFile>,
            packagePartProvider: (GlobalSearchScope) -> PackagePartProvider,
            libraryRoots: List<VirtualFile>,
            isJvm: Boolean,
        ): IncrementalJavaFileManager? {
            val project = kotlinCoreProjectEnvironment.project
            var javaFileManager: IncrementalJavaFileManager? = null
            project.apply {
                registerService(
                    KotlinMessageBusProvider::class.java,
                    KotlinProjectMessageBusProvider::class.java,
                )
                FirStandaloneServiceRegistrar.registerProjectServices(project)
                FirStandaloneServiceRegistrar.registerProjectExtensionPoints(project)
                FirStandaloneServiceRegistrar.registerProjectModelServices(
                    project,
                    kotlinCoreProjectEnvironment.parentDisposable,
                )

                registerService(
                    KotlinModificationTrackerFactory::class.java,
                    KotlinStandaloneModificationTrackerFactory::class.java,
                )
                // KSP2 は常にアクセスできる Token だが、analyze の外に持ち出した値の利用を検出するため、寿命を analyze の中に限る（LIF-02）
                registerService(
                    KotlinLifetimeTokenFactory::class.java,
                    AnalysisScopeLifetimeTokenFactory::class.java,
                )

                // Despite being a static implementation, this is only used by IDE tests
                registerService(
                    KotlinAnnotationsResolverFactory::class.java,
                    KotlinStandaloneAnnotationsResolverFactory(project, ktFiles),
                )
                registerService(
                    KotlinDeclarationProviderFactory::class.java,
                    IncrementalKotlinDeclarationProviderFactory(this, kotlinCoreProjectEnvironment.environment),
                )
                registerService(
                    KotlinDirectInheritorsProvider::class.java,
                    StandaloneDirectInheritorsProvider::class.java,
                )
                registerService(
                    KotlinDeclarationProviderMerger::class.java,
                    FallbackDeclarationProviderMerger(KotlinStandaloneDeclarationProviderMerger(this)),
                )
                // JS・Wasm・Native の klib を読むと、パッケージの provider を合成する merger が要る（KSP2 の版の AA には無かった。KMP-01）。
                // Standalone の merger は KotlinStandalonePackageProvider しか合成できず、増分用の provider を渡すと落ちるので、合成するだけのものを使う
                registerService(
                    KotlinPackageProviderMerger::class.java,
                    CompositePackageProviderMerger,
                )
                // Package provider factory requires binary library roots to discover packages
                // declared in precompiled KLIBs (e.g. for Kotlin/Native and JS/Wasm targets).
                registerService(
                    KotlinPackageProviderFactory::class.java,
                    IncrementalKotlinPackageProviderFactory(project, libraryRoots),
                )

                registerService(
                    SealedClassInheritorsProvider::class.java,
                    LLSealedInheritorsProvider::class.java,
                )

                registerService(
                    KotlinPackagePartProviderFactory::class.java,
                    KotlinStaticPackagePartProviderFactory(packagePartProvider),
                )

                registerService(
                    KotlinPlatformSettings::class.java,
                    KotlinStandalonePlatformSettings(),
                )
                // replace KaFirStopWorldCacheCleaner with no op implementation
                registerService(KaFirCacheCleaner::class.java, NoOpCacheCleaner::class.java)

                if (isJvm) {
                    val rootsIndex = JvmDependenciesDynamicCompoundIndex(true)
                    val fileFinderFactory = CliVirtualFileFinderFactory(rootsIndex, false, null)
                    // VirtualFileFinderFactory, MetadataFinderFactory, and PackageIndex are already
                    // registered during project environment creation with separate indices, so we use
                    // replaceService to point them at our own custom rootsIndex.
                    replaceService(VirtualFileFinderFactory::class.java, fileFinderFactory)
                    replaceService(
                        MetadataFinderFactory::class.java,
                        CliMetadataFinderFactory(fileFinderFactory),
                    )
                    replaceService(PackageIndex::class.java, JvmDependenciesPackageIndex(rootsIndex))
                    javaFileManager = IncrementalJavaFileManager(kotlinCoreProjectEnvironment, rootsIndex)
                    registerService(IncrementalJavaFileManager::class.java, javaFileManager)
                }
            }
            return javaFileManager
        }

        private fun <T : Any> MockProject.replaceService(
            serviceInterface: Class<T>,
            serviceImplementation: T,
        ) {
            picoContainer.unregisterComponent(serviceInterface.name)
            registerService(serviceInterface, serviceImplementation)
        }
    }

    /*
     * NoOp implementation of the KaFirCacheCleaner
     *
     * The stop world cache cleaner that is registered by default [KaFirStopWorldCacheCleaner] can
     * get analysis session into an invalid state which leads to build failures.
     */
    internal class NoOpCacheCleaner : KaFirCacheCleaner {
        override fun enterAnalysis() {}

        override fun exitAnalysis() {}

        override fun scheduleCleanup() {}
    }

    // 上流は SAM の匿名クラスを登録していた。クラスとして登録するため名前を付けた
    internal class NoopPluginProblemReporter : PluginProblemReporter {
        override fun createPluginExceptionByClass(
            message: String,
            cause: Throwable?,
            pluginClass: Class<*>,
        ): PluginException = PluginException(message, cause, null)
    }
}

/** ProjectModel のうち 1 実行単位の解析に要る部分（パスは rootDir で解決する）。 */
internal class ModelView(
    private val model: ProjectModel,
    unitName: String,
) {
    private val root = File(model.rootDir)
    val rootDir: String get() = model.rootDir
    val unit = model.units.singleOrNull { it.name == unitName } ?: error("実行単位 $unitName が ProjectModel に無い")
    val compilation: CompilationModel =
        model.compilations.singleOrNull { it.name == unit.analysisCompilation }
            ?: error("Compilation ${unit.analysisCompilation}（実行単位 $unitName）が ProjectModel に無い")
    private val sourceSetsByName = model.sourceSets.associateBy { it.name }

    /** Compilation の SourceSet と、その dependsOn の閉包を、上流が先になる順に並べたもの。 */
    val sourceSetsInDependencyOrder: List<SourceSetModel> =
        buildList {
            val visited = mutableSetOf<String>()

            fun visit(name: String) {
                if (!visited.add(name)) return
                val sourceSet = sourceSetsByName[name] ?: error("SourceSet $name が ProjectModel に無い")
                sourceSet.dependsOn.forEach(::visit)
                // friend は friend 依存として参照するので、先に作る
                sourceSet.friendOf.forEach(::visit)
                add(sourceSet)
            }
            compilation.sourceSets.forEach(::visit)
        }

    fun resolve(path: String): Path = root.resolve(path).toPath().normalize()

    fun sourceRoots(
        sourceSet: SourceSetModel,
        includeJava: Boolean,
    ): List<Path> =
        (sourceSet.kotlinSourceRoots + (if (includeJava) sourceSet.javaSourceRoots else emptyList()) + sourceSet.upstreamGeneratedRoots)
            .map(::resolve)
            .distinct()

    fun upstreamGeneratedRoots(sourceSet: String): List<Path> = sourceSetsByName.getValue(sourceSet).upstreamGeneratedRoots.map(::resolve)

    fun languageVersionSettings(): LanguageVersionSettings {
        val options = compilation.compilerOptions
        val languageVersion = options.languageVersion?.let(LanguageVersion::fromVersionString) ?: LanguageVersion.LATEST_STABLE
        val apiVersion =
            options.apiVersion?.let(LanguageVersion::fromVersionString)?.let(ApiVersion::createByLanguageVersion)
                ?: ApiVersion.createByLanguageVersion(languageVersion)
        val multiplatform = sourceSetsInDependencyOrder.size > 1 || sourceSetsInDependencyOrder.any { it.platform == PlatformKind.Common }
        return LanguageVersionSettingsImpl(
            languageVersion,
            apiVersion,
            analysisFlags = mapOf(AnalysisFlags.optIn to options.optIns),
            specificFeatures =
                buildMap {
                    put(LanguageFeature.AnnotationDefaultTargetMigrationWarning, LanguageFeature.State.ENABLED)
                    put(LanguageFeature.PropertyParamAnnotationDefaultTargetMode, LanguageFeature.State.ENABLED)
                    // 無いと expect / actual がすべてエラーになる（ADR-009 決定 2）
                    if (multiplatform) put(LanguageFeature.MultiPlatformProjects, LanguageFeature.State.ENABLED)
                },
        )
    }
}

internal fun PlatformKind.toTargetPlatform(jvmTarget: String?): TargetPlatform =
    when (this) {
        PlatformKind.Jvm, PlatformKind.Android ->
            JvmPlatforms.jvmPlatformByTargetVersion(jvmTarget?.let(JvmTarget::fromString) ?: JvmTarget.DEFAULT)
        PlatformKind.Common -> CommonPlatforms.defaultCommonPlatform
        PlatformKind.Js -> JsPlatforms.defaultJsPlatform
        PlatformKind.Wasm -> WasmPlatforms.wasmJs
        PlatformKind.Native -> NativePlatforms.unspecifiedNativePlatform
    }

/**
 * Standalone の merger は KotlinStandaloneDeclarationProvider どうししか合成できない。KMP で別の SourceSet のソース（増分用の provider、
 * 合成済みの provider）が依存に混ざると落ちるので、そのときは順に問い合わせるだけの provider にする（BKMP-01、JS の Compilation）。
 */
@OptIn(KaPlatformInterface::class, KaImplementationDetail::class)
private class FallbackDeclarationProviderMerger(
    private val standalone: KotlinDeclarationProviderMerger,
) : KotlinDeclarationProviderMerger {
    override fun merge(providers: List<KotlinDeclarationProvider>): KotlinDeclarationProvider =
        if (providers.all { it is KotlinStandaloneDeclarationProvider }) {
            standalone.merge(providers)
        } else {
            KotlinCompositeDeclarationProvider.create(providers)
        }
}

/** パッケージの provider を順に問い合わせるだけの merger（KMP-01）。 */
private object CompositePackageProviderMerger : KotlinPackageProviderMerger {
    override fun merge(providers: List<KotlinPackageProvider>): KotlinPackageProvider = KotlinCompositePackageProvider.create(providers)
}
