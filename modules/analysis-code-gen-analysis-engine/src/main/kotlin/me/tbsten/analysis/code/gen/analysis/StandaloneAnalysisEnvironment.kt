@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiJavaFile
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Path

/**
 * [AnalysisEnvironment] の実装（ADR-060）。
 *
 * - 追加だけの変更は、セッションを保ったまま content scope と provider に足し、ソースのキャッシュを捨てる（ADR-010、KSP2 と同じ）
 * - 変更・削除を含むとき、または [rebuildOnEveryChange] のときは、セッションを作り直して、これまでに足したファイルを入れ直す。
 *   既存ファイルの PSI を差し替える手段が KSP2 の手順に無いため（エンジンの 1 回の実行では生成物の追加しか起きない）
 * - [sessionCache] があれば、実行単位の入力が前回と同じ間は、セッションをビルドをまたいで使い回す（ADR-140）。
 *   Kotlin のソースだけが少し変わったときは、作り直さず環境の中で更新する（ADR-143）
 */
internal class StandaloneAnalysisEnvironment(
    private val model: ProjectModel,
    private val unitName: String,
    private val rebuildOnEveryChange: Boolean,
    /** ビルドをまたいでセッションを保つ置き場（ADR-140）。null なら実行単位の終わりにセッションを閉じる。 */
    private val sessionCache: SessionCache? = null,
) : AnalysisEnvironment {
    private val view = ModelView(model, unitName)
    private val root = File(model.rootDir)

    /** これまでに applyChanges で足したファイル（SourceSet 名 → パス）。作り直すときに入れ直す。 */
    private val addedFiles: Map<String, MutableSet<Path>> = view.sourceSetsInDependencyOrder.associate { it.name to linkedSetOf<Path>() }
    private val cacheKey: SessionCache.Key? =
        sessionCache?.let { SessionCache.Key(model.rootDir, unitName, view.compilation, view.sourceSetsInDependencyOrder) }
    private val cacheSnapshot: SessionCache.Snapshot? = sessionCache?.let { SessionCache.capture(view) }
    override var sessionOrigin: String = "created"
        private set

    private var session: AaSession = openSession()

    /** 保ったセッションを使い回してよいか。作り直した・失敗した環境は、状態が最初のソースだけではないので返さない。 */
    private var reusable = sessionCache != null && !rebuildOnEveryChange
    private var closed = false

    override val project: Project get() = checkOpen().project

    override val moduleGraph: AnalysisModuleGraph = ModelModuleGraph(view, model)

    override fun sourceModule(module: ModuleId): KaSourceModule = checkOpen().sourceModules[module.value] ?: unknown(module)

    override fun libraryModules(module: ModuleId): List<KaLibraryModule> {
        sourceModule(module)
        return checkOpen().libraryModules
    }

    override fun kotlinFiles(module: ModuleId): List<KtFile> {
        val files = checkOpen().kotlinFiles[module.value] ?: unknown(module)
        val upstream = view.upstreamGeneratedRoots(module.value)
        return files
            .filter { file -> upstream.none { Path.of(file.virtualFilePath).startsWith(it) } }
            .sortedBy { it.virtualFilePath }
    }

    override fun javaFiles(module: ModuleId): List<PsiJavaFile> =
        (checkOpen().javaFiles[module.value] ?: unknown(module)).sortedBy { it.virtualFile.path }

    override fun applyChanges(changes: SourceChangeSet): AnalysisInvalidationResult {
        val current = checkOpen()
        val moduleName = changes.module.value
        if (moduleName !in current.sourceModules) unknown(changes.module)
        (changes.added + changes.modified).forEach { (id, content) -> syncToDisk(resolve(id), content) }
        val added = changes.added.keys.map(::resolve)
        val removed = changes.removed.map(::resolve).toSet()
        val known = addedFiles.getValue(moduleName)

        if (rebuildOnEveryChange || changes.modified.isNotEmpty() || changes.removed.isNotEmpty()) {
            known += added
            known -= removed
            reusable = false
            rebuild()
        } else {
            // ⭐️ 既存ファイルのパスは 1 回だけ集める（ファイルごとに全件を舐めると 5,000 ファイルで 2,500 万回の Path 生成になる）
            val existing =
                current.kotlinFiles.values
                    .flatten()
                    .mapTo(HashSet()) { Path.of(it.virtualFilePath) }
            val newFiles = added.filter { it !in known && it !in existing }
            known += newFiles
            current.dropCaches()
            if (newFiles.isNotEmpty()) current.addFiles(moduleName, newFiles)
        }
        return AnalysisInvalidationResult(
            affectedModules = setOf(changes.module) + moduleGraph.dependents(changes.module),
            addedFiles = changes.added.keys,
            removedFiles = changes.removed,
            modifiedFiles = changes.modified.keys,
        )
    }

    override fun invalidate() {
        reusable = false
    }

    override fun close() {
        if (closed) return
        closed = true
        if (reusable && sessionCache != null) {
            sessionCache.release(cacheKey!!, cacheSnapshot!!, session)
        } else {
            session.close()
        }
    }

    /**
     * 保ったセッションがあれば使い、無ければ作る。ソースの Kotlin だけが変わっていたら、作り直さず環境の中で更新する（ADR-143）。
     * 更新できなかった・古いセッションは、新しいものを作ったあとに閉じる（ADR-140）。
     */
    private fun openSession(): AaSession {
        val lookup = sessionCache?.acquire(cacheKey!!, cacheSnapshot!!)
        lookup?.let { sessionOrigin = it.reason }
        val stale = lookup?.stale?.toMutableList() ?: mutableListOf()
        try {
            lookup?.session?.let { kept ->
                // ⭐️ 持ち越すとき手放したスタブ木を戻す（ADR-156）。戻せなかった環境は壊れているので、閉じて作り直す
                val restored = runCatching { kept.restoreAfterIdle() }
                if (restored.isFailure) {
                    stale += kept
                    sessionOrigin = "created (スタブ木を戻せなかった: ${restored.exceptionOrNull()?.javaClass?.simpleName})"
                    return@let
                }
                if (lookup.pending.isEmpty()) return kept
                val updated = runCatching { kept.updateSources(lookup.pending) }
                if (updated.getOrNull() == true) {
                    sessionOrigin = "updated (${lookup.pending.size} files)"
                    return kept
                }
                // 更新できなかった（途中で失敗した環境は壊れている）。閉じて作り直す
                stale += kept
                sessionOrigin = "created (環境の中で更新できなかった${updated.exceptionOrNull()?.let { ": ${it.javaClass.simpleName}" }.orEmpty()})"
            }
            return AaSession.create(model, unitName)
        } finally {
            stale.forEach { runCatching { it.close() } }
        }
    }

    private fun rebuild() {
        session.close()
        // ディスクから消えたファイルは入れ直さない
        addedFiles.values.forEach { files -> files.removeAll { !it.toFile().isFile } }
        session = AaSession.create(model, unitName, addedFiles.mapValues { it.value.toList() })
    }

    private fun resolve(id: SourceFileId): Path = root.resolve(id.path).toPath().normalize()

    private fun syncToDisk(
        path: Path,
        content: String,
    ) {
        val file = path.toFile()
        // ⭐️ 文字列に直して比べず、バイトのまま比べる（全ファイルぶん毎回 Reader / Writer の割り当てが出ていた）
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) return
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
    }

    private fun checkOpen(): AaSession {
        check(!closed) { "解析環境（実行単位 $unitName）は閉じている" }
        return session
    }

    private fun unknown(module: ModuleId): Nothing =
        throw IllegalArgumentException("モジュール ${module.value} は実行単位 $unitName の解析環境に無い: ${addedFiles.keys}")
}

/**
 * 無効化の影響範囲を求める Module Graph（MOD-01・03、ADR-081）。
 *
 * [dependents] は環境に入っている SourceSet だけでなく、[ProjectModel] の全 SourceSet を見る。
 * 同じ Compilation に入らない兄弟（例: iosArm64Main と iosSimulatorArm64Main）の無効化も呼び出し側に伝えるため。
 *
 * 影響が伝わる関係は 2 つ:
 * - regular / expect-actual: `dependsOn` の逆向き（common → actual を持つ platform。actual は dependsOn の先にあるので同じ向き）
 * - friend: 同じ target の `main` 以外の Compilation（test など）は、`main` の SourceSet の internal を見る。
 *   main の SourceSet が変わると、その Compilation の defaultSourceSet（とその下流）も影響を受ける
 */
internal class ModelModuleGraph(
    view: ModelView,
    model: ProjectModel,
) : AnalysisModuleGraph {
    override val modules: Set<ModuleId> = view.sourceSetsInDependencyOrder.map { ModuleId(it.name) }.toSet()

    private val edges: Map<String, Set<String>> =
        buildMap<String, MutableSet<String>> {
            fun edge(
                from: String,
                to: String,
            ) {
                getOrPut(from) { linkedSetOf() } += to
            }
            model.sourceSets.forEach { s -> s.dependsOn.forEach { up -> edge(up, s.name) } }
            model.compilations
                .filter { it.compilationName != "main" }
                .forEach { friend ->
                    model.compilations
                        .filter { it.compilationName == "main" && it.targetName == friend.targetName }
                        .forEach { main -> main.sourceSets.forEach { edge(it, friend.defaultSourceSet) } }
                }
        }

    override fun dependents(module: ModuleId): Set<ModuleId> {
        val result = linkedSetOf<String>()
        val queue = ArrayDeque(listOf(module.value))
        while (queue.isNotEmpty()) {
            edges[queue.removeFirst()].orEmpty().filter { result.add(it) }.forEach(queue::addLast)
        }
        result.remove(module.value)
        return result.map(::ModuleId).toSet()
    }
}
