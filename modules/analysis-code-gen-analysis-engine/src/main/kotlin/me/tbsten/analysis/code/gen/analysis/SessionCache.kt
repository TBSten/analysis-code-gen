@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.analysis

import me.tbsten.analysis.code.gen.model.CompilationModel
import me.tbsten.analysis.code.gen.model.SourceSetModel
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat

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
     * [pending] が空でないときは、[session] のソースが前回と違うので、呼び出し側が [AaSession.updateSources] で反映してから使う
     * （反映できなかったら閉じて作り直す。ADR-143）。
     */
    class Lookup(
        val session: AaSession?,
        val stale: List<AaSession>,
        val pending: List<SourceChange> = emptyList(),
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
        var pending: List<SourceChange> = emptyList()
        var purged = false
        var reason = "reused"
        synchronized(lock) {
            val now = clock()
            val expired = idle.filter { now - it.idleSince > idleLimitMillis }
            idle.removeAll(expired.toSet())
            toClose += expired.map { it.session }
            val memo = HashMap<Pair<String, String>, String>()

            fun changedEntries(e: Entry) =
                e.snapshot.libraries
                    .filter { (path, stamp) ->
                        memo.getOrPut(path to e.key.rootDir) { currentStamp(path, e.key.rootDir) } !=
                            stamp
                    }.keys

            // ⭐️ ほかの実行単位のセッションが、プロジェクト依存の出力ディレクトリ（main の classes など）だけで「変わった」ときは、ここでは触らない。
            // その出力は、別のタスク（compileKotlin）が走る前後で一時的に無い・空になり（`clean` のあと）、その実行単位が借りるときには元の中身に戻る。
            // 借りる側が見れば足りるので、いま閉じると、関係の無い実行単位のセッションが毎回捨てられ、作り直しになる
            val changed =
                idle.filter { e ->
                    val paths = changedEntries(e)
                    paths.isNotEmpty() && (e.key == key || paths.any { !isProjectOutputDirectory(it, e.key.rootDir) })
                }
            if (changed.isNotEmpty()) {
                // ⭐️ jar の目次は全環境で共有され、最後の 1 つが閉じるまで捨てられないので、古い目次が新しいセッションに残らないようにする。
                // 変わったのが次のものだけなら、そのクラスパスを持つセッションだけを捨て、関係のない実行単位（依存先のプロジェクト自身など）の
                // セッションは残す。巻き添えにすると、次のビルドでまた作り直しになる（ADR-143）
                // - ビルドのルートの下のクラスの出力ディレクトリ（プロジェクト依存。目次を使わない）
                // - jar（その jar のぶんの目次だけを捨てる）
                // klib・JDK など、ほかが変わったときは、保っているものを全部閉じる
                val changedPaths = changed.flatMap { e -> changedEntries(e).map { it to e.key.rootDir } }.toSet()
                val jars = changedPaths.filter { (path, root) -> !isProjectOutputDirectory(path, root) }.map { it.first }.distinct()
                val onlyJarsAndOutputs = jars.all { it.endsWith(".jar") && File(it).isFile }
                if (onlyJarsAndOutputs && KotlinCoreProjectEnvironmentManager.invalidateJars(jars)) {
                    idle.removeAll(changed.toSet())
                    changed.forEach { if (it.key == key) stale += it.session else toClose += it.session }
                } else {
                    toClose += idle.map { it.session }
                    idle.clear()
                }
                purged = true
            }
            val match = idle.lastOrNull { it.key == key }
            if (match != null) idle.remove(match)
            val unchanged = match?.takeIf { it.snapshot == snapshot }?.session
            // ⭐️ クラスパスが同じでソースの Kotlin だけが少し変わったときは、作り直さず環境の中で更新する（ADR-143）
            val updatable = if (match != null && unchanged == null) inPlaceChanges(match.session, match.snapshot, snapshot) else null
            found = unchanged ?: updatable?.let { match!!.session }
            if (updatable != null) pending = updatable
            if (match != null && found == null) stale += match.session
            reason =
                when {
                    unchanged != null -> "reused"
                    updatable != null -> "updating (${updatable.size} files)"
                    match == null && purged -> "created (クラスパスが変わった)"
                    match == null -> "created (保っている環境が無い)"
                    match.snapshot.sources != snapshot.sources -> "created (ソースが変わった)"
                    else -> "created (クラスパスが変わった)"
                }
        }
        toClose.forEach(::closeQuietly)
        return Lookup(found, stale, pending, reason)
    }

    /**
     * [old] から [new] へ、環境の中で更新してよいときの変更。クラスパスなどが違う・Java / kts が変わった・変更が多い・何度も更新した、は null（作り直す）。
     * 更新は provider を重ねるので、多いときは作り直して 1 つにまとめたほうが速い。
     */
    private fun inPlaceChanges(
        session: AaSession,
        old: Snapshot,
        new: Snapshot,
    ): List<SourceChange>? {
        if (old.libraries != new.libraries || session.updateCount >= MAX_IN_PLACE_UPDATES) return null
        val changes = mutableListOf<SourceChange>()
        for ((key, hash) in new.sources) {
            val before = old.sources[key]
            if (before != hash) changes += changeOf(key, if (before == null) SourceChange.Kind.Added else SourceChange.Kind.Modified)
        }
        for (key in old.sources.keys) if (key !in new.sources) changes += changeOf(key, SourceChange.Kind.Removed)
        if (changes.isEmpty() || changes.any { !it.path.toString().endsWith(".kt") }) return null
        if (changes.size > maxOf(MIN_IN_PLACE_FILES, new.sources.size / 2)) return null
        return changes
    }

    private fun changeOf(
        key: String,
        kind: SourceChange.Kind,
    ) = SourceChange(
        key.substringBefore(':'),
        java.nio.file.Path
            .of(key.substringAfter(':')),
        kind,
    )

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
        // ⭐️ 持ち越す量を減らす（失敗しても使い回しに影響しない）
        runCatching { session.shrinkForIdle() }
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

        /** 同じセッションの中でソースを更新してよい回数。超えたら作り直す（ADR-143）。 */
        const val MAX_IN_PLACE_UPDATES: Int = 8

        /** 環境の中で更新してよい変更ファイル数の下限（全ファイルの半分と大きいほう）。 */
        const val MIN_IN_PLACE_FILES: Int = 50

        /** 1 つの daemon（エンジンの ClassLoader）で共有する置き場。 */
        val shared: SessionCache = SessionCache()

        private val sourceExtensions = setOf("kt", "java", "kts")

        /** まだ無い・空のクラスの出力ディレクトリの目印。 */
        private const val EMPTY_OUTPUT_DIRECTORY = "empty-output-directory"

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

        private fun isUnder(
            file: File,
            rootDir: String,
        ): Boolean =
            file.absoluteFile
                .toPath()
                .normalize()
                .startsWith(File(rootDir).absoluteFile.toPath().normalize())

        /**
         * [path] がビルドのルートの下にあるクラスの出力ディレクトリか（プロジェクト依存の出力。JDK・klib は含めない）。
         *
         * ⭐️ `clean` で消えて今は無いディレクトリも出力として数える。test の実行単位のクラスパスは main の出力ディレクトリを含むので、
         * `clean` のあとは必ずこれが「変わった」ことになる。ここで出力と見なさないと、無関係な main のセッションまで巻き添えで閉じて作り直し、
         * `clean` を挟むビルドは毎回、環境の作成と最初の問い合わせの手間（約 100〜300ms）を払う。
         * 拡張子のあるもの（jar・klib）は、無いときも出力ではない（jar は目次を捨てる対象、klib は全部閉じる対象）。
         */
        private fun isProjectOutputDirectory(
            path: String,
            rootDir: String,
        ): Boolean {
            val file = File(path)
            if (!isUnder(file, rootDir)) return false
            return if (file.exists()) {
                file.isDirectory && !File(file, "lib/modules").isFile
            } else {
                file.extension.isEmpty()
            }
        }

        /** [path] の目印。[rootDir] の下なら中身、外なら更新時刻と大きさ。JDK のディレクトリは `lib/modules` と `release` だけ。 */
        fun stampOf(
            path: String,
            rootDir: String,
        ): String {
            val file = File(path)
            val inBuild = isUnder(file, rootDir)
            return when {
                // ⭐️ ビルドの下の、まだ無い（`clean` のあと）か空のクラスの出力ディレクトリは同じ目印にする。Gradle は clean のあと、
                // 空のディレクトリを作ったり作らなかったりするので、区別すると test の実行単位のクラスパス（main の出力ディレクトリ）が
                // 毎回「変わった」ことになり、`clean` を挟むビルドで保ったセッションを使えない
                !file.exists() -> if (inBuild && file.extension.isEmpty()) EMPTY_OUTPUT_DIRECTORY else "missing"
                file.isFile -> if (inBuild) contentStamp(listOf(file)) else "${file.length()}:${file.lastModified()}"
                File(file, "lib/modules").isFile ->
                    listOf(File(file, "lib/modules"), File(file, "release")).joinToString(",") { "${it.length()}:${it.lastModified()}" }
                inBuild ->
                    file
                        .walkTopDown()
                        .filter { it.isFile }
                        .sortedBy { it.path }
                        .toList()
                        .let { files -> if (files.isEmpty()) EMPTY_OUTPUT_DIRECTORY else contentStamp(files) }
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

        // ⭐️ 1 バイトごとに String.format しない（snapshot のたびに全ファイルぶん呼ばれ、割り当てが大きかった）
        private fun ByteArray.toHex(): String = HexFormat.of().formatHex(this)
    }
}
