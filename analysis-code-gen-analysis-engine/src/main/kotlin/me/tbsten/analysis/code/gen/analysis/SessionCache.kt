@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.analysis

import me.tbsten.analysis.code.gen.model.CompilationModel
import me.tbsten.analysis.code.gen.model.SourceSetModel
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File
import java.security.MessageDigest

/**
 * ビルドをまたいで保つ AA のセッション（[AaSession]）の置き場（ADR-140）。
 *
 * 同じ daemon（エンジンの ClassLoader）で次のビルドが同じ実行単位を処理するとき、セッションを作り直さずに使い回す。
 * ライブラリの解決結果（jar の索引・klib の読み込み・stdlib の宣言）が残るので、環境の作成と、最初の問い合わせの固定の手間が省ける。
 *
 * 使い回してよいのは、実行単位の入力が前回と完全に同じときだけ。違うものは捨てて作り直す（ADR-060 の「変更は作り直し」と同じ）。
 * - [Key]: ProjectModel のうち解析に効く部分（Compilation・SourceSet・実行単位の名前）
 * - [Snapshot]: ソースファイルの中身の SHA-256 と、クラスパス・friend・JDK の更新時刻と大きさ
 *
 * 借りている間はほかの実行単位が使えない（[acquire] は置き場から外す）。返すとき（[release]）に生成物を外して最初のソースだけの状態に戻し、
 * ソースの解決結果は捨てる。アイドルのとき保持するのはライブラリの状態と PSI だけにして、daemon のヒープを増やしすぎない。
 */
internal class SessionCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val idleLimitMillis: Long = IDLE_LIMIT_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    internal data class Key(
        val rootDir: String,
        val unitName: String,
        val compilation: CompilationModel,
        val sourceSets: List<SourceSetModel>,
    )

    internal data class Snapshot(
        /** ソースファイルの絶対パス → 中身の SHA-256。 */
        val sources: Map<String, String>,
        /**
         * クラスパス・friend・JDK の絶対パス → 目印。ビルドのルートの下にあるもの（プロジェクト依存の出力。`clean` のたびに同じ中身が作り直される）は
         * 中身の SHA-256、外にあるもの（Gradle のキャッシュの jar など）は更新時刻と大きさ。ディレクトリは中のファイルすべて。
         */
        val libraries: Map<String, String>,
    )

    private class Entry(
        val key: Key,
        val snapshot: Snapshot,
        val session: AaSession,
        val idleSince: Long,
    )

    private val lock = Any()
    private val idle = mutableListOf<Entry>()

    /** 置き場の数（テスト用）。 */
    fun size(): Int = synchronized(lock) { idle.size }

    /**
     * [acquire] の結果。[session] が null なら呼び出し側が作る。[stale] は同じ鍵でソースが変わった古いセッションで、
     * 新しいセッションを作ったあとに [AaSession.close] する（先に閉じると jar の目次が全部捨てられ、新しいセッションが読み直す）。
     */
    class Lookup(
        val session: AaSession?,
        val stale: List<AaSession>,
        /** 使い回せたか、作り直す理由（`--info` のログ用。ADR-039・140）。 */
        val reason: String,
    )

    /**
     * [key] と [snapshot] が同じセッションを借りる。無ければ [Lookup.session] は null（呼び出し側が作る）。
     * ついでに、クラスパスが変わったセッションと、長く使われていないものをすべて閉じる。
     */
    fun acquire(
        key: Key,
        snapshot: Snapshot,
        currentStamp: (path: String, rootDir: String) -> String = ::stampOf,
    ): Lookup {
        val toClose = mutableListOf<AaSession>()
        val stale = mutableListOf<AaSession>()
        val found: AaSession?
        var purged = false
        var reason = "reused"
        synchronized(lock) {
            val now = clock()
            val expired = idle.filter { now - it.idleSince > idleLimitMillis }
            idle.removeAll(expired.toSet())
            toClose += expired.map { it.session }
            // ⭐️ 保っているどれかの jar・クラスパスが変わったら、全部閉じる。jar の目次は全環境で共有され、最後の 1 つが閉じるまで
            // 捨てられないので、古い目次が新しいセッションに残らないようにするため
            val memo = HashMap<Pair<String, String>, String>()
            if (idle.any { e ->
                    e.snapshot.libraries.any { (path, stamp) ->
                        memo.getOrPut(path to e.key.rootDir) { currentStamp(path, e.key.rootDir) } != stamp
                    }
                }
            ) {
                toClose += idle.map { it.session }
                idle.clear()
                purged = true
            }
            val match = idle.lastOrNull { it.key == key }
            if (match != null) idle.remove(match)
            found = match?.takeIf { it.snapshot == snapshot }?.session
            if (match != null && found == null) stale += match.session
            reason =
                when {
                    found != null -> "reused"
                    match == null && purged -> "created (クラスパスが変わったので保っていた環境を捨てた)"
                    match == null -> "created (保っている環境が無い)"
                    match.snapshot.sources != snapshot.sources -> "created (ソースが変わった)"
                    else -> "created (クラスパスが変わった)"
                }
        }
        toClose.forEach(::closeQuietly)
        return Lookup(found, stale, reason)
    }

    /** セッションを返す。巻き戻せなければ（Java の生成物があるなど）閉じる。 */
    fun release(
        key: Key,
        snapshot: Snapshot,
        session: AaSession,
    ) {
        val reset =
            try {
                session.resetToBase()
            } catch (_: Throwable) {
                false
            }
        if (!reset) {
            closeQuietly(session)
            return
        }
        KotlinCoreProjectEnvironmentManager.releaseOpenFiles()
        val overflow = mutableListOf<AaSession>()
        synchronized(lock) {
            // 同じ鍵が先に返されていたら、新しいほうを残す
            idle.filter { it.key == key }.forEach { old ->
                idle.remove(old)
                overflow += old.session
            }
            idle += Entry(key, snapshot, session, clock())
            while (idle.size > maxEntries) overflow += idle.removeAt(0).session
        }
        overflow.forEach(::closeQuietly)
    }

    /** 保っているセッションをすべて閉じる。 */
    fun clear() {
        val all =
            synchronized(lock) {
                idle.map { it.session }.also { idle.clear() }
            }
        all.forEach(::closeQuietly)
    }

    private fun closeQuietly(session: AaSession) {
        runCatching { session.close() }
    }

    companion object {
        /** 保つセッションの数の上限（KMP の共通 + 3 プラットフォームを入れてもあふれない大きさ）。 */
        const val MAX_ENTRIES: Int = 8

        /** 使われないまま残す時間（エンジンの ClassLoader の再利用と同じ。ADR-084）。 */
        const val IDLE_LIMIT_MILLIS: Long = 10 * 60 * 1000

        /** 1 つの daemon（エンジンの ClassLoader）で共有する置き場。 */
        val shared: SessionCache = SessionCache()

        private val sourceExtensions = setOf("kt", "java", "kts")

        /** [view] の実行単位の、いまのディスク上の入力。 */
        fun capture(view: ModelView): Snapshot {
            val sources = linkedMapOf<String, String>()
            val digest = MessageDigest.getInstance("SHA-256")
            val compilation = view.compilation
            val isJvm =
                compilation.platform.let {
                    it == me.tbsten.analysis.code.gen.model.PlatformKind.Jvm ||
                        it == me.tbsten.analysis.code.gen.model.PlatformKind.Android
                }
            for (sourceSet in view.sourceSetsInDependencyOrder) {
                for (root in view.sourceRoots(sourceSet, includeJava = isJvm)) {
                    val dir = root.toFile()
                    if (!dir.exists()) continue
                    // SourceModuleBuilder と同じ集め方（kt / java / kts）
                    for (file in dir.walk()) {
                        if (file.isDirectory || file.extension.lowercase() !in sourceExtensions) continue
                        digest.reset()
                        sources["${sourceSet.name}:${file.absolutePath}"] = digest.digest(file.readBytes()).toHex()
                    }
                }
            }
            val libraryPaths =
                (compilation.classpath + compilation.friendPaths).map { view.resolve(it).toString() } +
                    listOfNotNull(compilation.jdkHome?.takeIf { isJvm }?.let { view.resolve(it).toString() })
            return Snapshot(sources, libraryPaths.distinct().associateWith { stampOf(it, view.rootDir) })
        }

        /** [path] の目印。[rootDir] の下なら中身、外なら更新時刻と大きさ。JDK のディレクトリは `lib/modules` と `release` だけ。 */
        fun stampOf(
            path: String,
            rootDir: String,
        ): String {
            val file = File(path)
            val inBuild =
                file.absoluteFile
                    .toPath()
                    .normalize()
                    .startsWith(File(rootDir).absoluteFile.toPath().normalize())
            return when {
                !file.exists() -> "missing"
                file.isFile -> if (inBuild) contentStamp(listOf(file)) else "${file.length()}:${file.lastModified()}"
                File(file, "lib/modules").isFile ->
                    listOf(File(file, "lib/modules"), File(file, "release")).joinToString(",") { "${it.length()}:${it.lastModified()}" }
                inBuild ->
                    contentStamp(
                        file
                            .walkTopDown()
                            .filter { it.isFile }
                            .sortedBy { it.path }
                            .toList(),
                    )
                else -> {
                    val md = MessageDigest.getInstance("SHA-256")
                    file.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach {
                        md.update("${it.path}:${it.length()}:${it.lastModified()}\n".toByteArray())
                    }
                    md.digest().toHex()
                }
            }
        }

        private fun contentStamp(files: List<File>): String {
            val md = MessageDigest.getInstance("SHA-256")
            files.forEach {
                md.update(it.path.toByteArray())
                md.update(it.readBytes())
            }
            return md.digest().toHex()
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
