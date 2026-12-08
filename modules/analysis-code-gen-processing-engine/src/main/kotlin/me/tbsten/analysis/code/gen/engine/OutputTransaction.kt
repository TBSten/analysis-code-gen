@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.engine

import com.intellij.psi.PsiFile
import me.tbsten.analysis.code.gen.engine.spi.DuplicatePolicy
import me.tbsten.analysis.code.gen.engine.spi.OutputKind
import me.tbsten.analysis.code.gen.incremental.DirtyFileCalculator
import me.tbsten.analysis.code.gen.incremental.Hashes
import me.tbsten.analysis.code.gen.incremental.OutputDependencyKind
import me.tbsten.analysis.code.gen.incremental.OutputRecord
import me.tbsten.analysis.code.gen.model.ExecutionUnitModel
import me.tbsten.analysis.code.gen.processor.Dependencies
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File

/**
 * 出力トランザクション（ADR-014）。Stage（メモリ）→ Validate → Round Commit（staging に書く）→ Build Commit（出力ディレクトリと入れ替え）。
 *
 * 出力のキーは `<kotlin|java|resources>/<出力ルートからの相対パス>`。
 */
internal class OutputTransaction(
    private val rootDir: File,
    private val unit: ExecutionUnitModel,
    private val diagnostics: DiagnosticCollector,
) {
    class Entry(
        val kind: OutputKind,
        val relativePath: String,
        val content: ByteArray,
        val processorName: String,
        val round: Int,
        val dependencies: Dependencies,
        /** 前回の出力をそのまま引き継いだものなら、その記録（ADR-075）。今回の実行で書き直したら null の別の Entry に置き換わる。 */
        val retained: OutputRecord? = null,
    ) {
        val key: String get() = "${kind.dirName}/$relativePath"
    }

    /** Round Commit の結果。[added] は今回のラウンドで新しく増えた出力。 */
    class RoundCommit(
        val added: List<Entry>,
    )

    // ⭐️ モデルのパスは rootDir 相対でも絶対でもよい（CLI は絶対パスで渡す。ADR-040）。File(親, 絶対パス) は連結してしまうので resolve を使う
    private val stagingRoot = rootDir.resolve(unit.stagingDir)
    private val journal = rootDir.resolve(unit.cacheDir).resolve("commit-journal")
    private val committed = linkedMapOf<String, Entry>()
    private val staged = mutableListOf<Entry>()

    /** KSP 互換の重複検出用。Processor ごとの、これまでに書いたキー（ラウンドをまたぐ）。 */
    private val writtenBy = mutableMapOf<String, MutableSet<String>>()

    fun stagingDir(kind: OutputKind): File = File(stagingRoot, kind.dirName)

    /** このラウンドで、どの Processor からでも書かれた出力の staging 上のファイル（Round Commit で空になる）。 */
    fun stagedFiles(): List<File> = synchronized(this) { staged.map { stagingFile(it.kind, it.relativePath) } }

    /** Round Commit で [relativePath] が置かれる staging 上のファイル（絶対パス）。 */
    fun stagingFile(
        kind: OutputKind,
        relativePath: String,
    ): File = File(stagingDir(kind), relativePath).absoluteFile

    /** staging 上のファイルの、rootDir からの相対パス。 */
    fun stagingPath(entry: Entry): String = modelPath(File(stagingDir(entry.kind), entry.relativePath))

    /** staging のルート（[stagingPath] と同じ形のパス）。 */
    fun stagingRootPath(kind: OutputKind): String = modelPath(stagingDir(kind))

    /**
     * rootDir の中なら rootDir からの相対パス、外（CLI が絶対パスで渡した出力先など）なら絶対パス。
     * ファイルのキー（RoundFiles.rootRelative）と同じ形にそろえるので、`../` を含むパスにはしない。
     */
    private fun modelPath(file: File): String {
        val absolute = file.absoluteFile
        return if (absolute.startsWith(
                rootDir.absoluteFile,
            )
        ) {
            absolute.relativeTo(rootDir.absoluteFile).invariantSeparatorsPath
        } else {
            absolute.invariantSeparatorsPath
        }
    }

    private fun outputDir(kind: OutputKind): File =
        rootDir.resolve(
            when (kind) {
                OutputKind.Kotlin -> unit.outputDirs.kotlin
                OutputKind.Java -> unit.outputDirs.java
                OutputKind.Resource -> unit.outputDirs.resources
            },
        )

    fun prepare() {
        stagingRoot.deleteRecursively()
        stagingRoot.mkdirs()
    }

    /** 前回の commit が途中で止まったことを表す journal（FAIL-03、ADR-014）。 */
    fun hasInterruptedCommit(): Boolean = journal.exists()

    /** 前回の出力のうち、記録とずれているもの（無い・書き換えられている）。空なら記録どおり。 */
    fun mismatchedOutputs(records: List<OutputRecord>): List<String> =
        records
            .filter { r ->
                val file = outputFile(r.outputPath)
                !file.isFile || (r.contentHash.isNotEmpty() && Hashes.ofFile(file) != r.contentHash)
            }.map { it.outputPath }

    private fun outputFile(outputPath: String): File {
        val kind = OutputKind.entries.first { outputPath.startsWith(it.dirName + "/") }
        return File(outputDir(kind), outputPath.removePrefix(kind.dirName + "/"))
    }

    /**
     * 前回の出力のうち作り直さないもの [records] を、今回の出力として引き継ぐ（増分。ADR-075）。
     * staging に写し、解析対象には入れない（全件処理のラウンド 1 でも生成物は見えないため）。
     */
    fun retain(records: List<OutputRecord>) {
        for (r in records) {
            val kind = OutputKind.entries.first { r.outputPath.startsWith(it.dirName + "/") }
            val relative = r.outputPath.removePrefix(kind.dirName + "/")
            val content = outputFile(r.outputPath).readBytes()
            val target = File(stagingDir(kind), relative)
            target.parentFile.mkdirs()
            target.writeBytes(content)
            committed[r.outputPath] = Entry(kind, relative, content, r.processorName, 0, Dependencies.all, retained = r)
        }
    }

    /** 今回の出力の記録（次回の増分に使う）。 */
    fun records(): List<OutputRecord> =
        committed.values
            .sortedBy { it.key }
            .map { e ->
                e.retained ?: record(e)
            }

    private fun record(e: Entry): OutputRecord {
        val deps = e.dependencies
        val (kind, sources) =
            when (deps) {
                is Dependencies.Isolating -> OutputDependencyKind.Isolating to deps.files.map(::dependencyKey).toSet()
                is Dependencies.Aggregating -> OutputDependencyKind.Aggregating to deps.files.map(::dependencyKey).toSet()
                is Dependencies.All -> OutputDependencyKind.All to emptySet()
            }
        return OutputRecord(
            outputPath = e.key,
            processorName = e.processorName,
            kind = kind,
            sources = sources,
            externalInputs = deps.externalInputs.map(::externalKey).toSet(),
            contentHash = Hashes.of(e.content),
        )
    }

    private val rootRelative = RootRelative(rootDir)

    /** 生成物の置き場（staging・出力）ごとの、パスの接頭辞の判定と、依存キーに付ける接頭辞。 */
    private val generatedBases: List<Pair<RootRelative, String>> by lazy {
        OutputKind.entries.flatMap { kind ->
            listOf(stagingDir(kind), outputDir(kind)).map { base ->
                RootRelative(base) to
                    DirtyFileCalculator.GENERATED_PREFIX + kind.dirName + "/"
            }
        }
    }

    /** 依存するファイルのキー。ソースは rootDir 相対のパス、この実行単位の生成物（staging・出力）は `@out:<出力のキー>`。 */
    private fun dependencyKey(file: PsiFile): String {
        val raw = (file.virtualFile?.path ?: file.name).replace('\\', '/')
        // ⭐️ 絶対パスなら文字列の接頭辞で決める（File の startsWith・relativeTo は 1 ファイルごとに確保が多く、1,000 ファイルで目立つ。ACG-86）
        if (raw.startsWith("/")) {
            for ((base, prefix) in generatedBases) base.fast(raw)?.let { return prefix + it }
            rootRelative.fast(raw)?.let { return it }
        }
        val f = File(raw).let { if (it.isAbsolute) it else File(rootDir, raw) }.absoluteFile
        for (kind in OutputKind.entries) {
            for (base in listOf(stagingDir(kind), outputDir(kind))) {
                if (f.startsWith(base.absoluteFile)) {
                    return DirtyFileCalculator.GENERATED_PREFIX + kind.dirName + "/" +
                        f.relativeTo(base.absoluteFile).invariantSeparatorsPath
                }
            }
        }
        return if (f.startsWith(rootDir.absoluteFile)) f.relativeTo(rootDir.absoluteFile).invariantSeparatorsPath else raw
    }

    private fun externalKey(file: File): String {
        val f = file.absoluteFile
        return if (f.startsWith(rootDir)) f.relativeTo(rootDir).invariantSeparatorsPath else f.invariantSeparatorsPath
    }

    /** 外部入力のキー（[externalKey]）に対応するファイルの内容のハッシュ。無ければ空文字。 */
    fun externalHash(key: String): String = Hashes.ofFile(File(key).let { if (it.isAbsolute) it else File(rootDir, key) })

    /** 生成の呼び出し。パスの検査はここで行い、違反は呼び出し時点の [IllegalArgumentException]（API-06、TRM-06）。 */
    fun write(
        processorName: String,
        round: Int,
        kind: OutputKind,
        relativePath: String,
        content: ByteArray,
        dependencies: Dependencies,
        duplicatePolicy: DuplicatePolicy,
    ) {
        val path = checkRelativePath(relativePath)
        val entry = Entry(kind, path, content, processorName, round, dependencies)
        val written = synchronized(this) { writtenBy.getOrPut(processorName) { mutableSetOf() } }
        if (duplicatePolicy == DuplicatePolicy.ThrowKspException && entry.key in written) {
            // KSP の CodeGeneratorImpl と同じ例外（TRM-04 の KSP 側）
            throw FileAlreadyExistsException(stagingFile(kind, path), reason = "$processorName が同じファイルを 2 回作った")
        }
        synchronized(this) {
            written += entry.key
            staged += entry
        }
    }

    /** このラウンドで書いた出力（まだ Round Commit 前）の中身を差し替える。依存・Processor・ラウンドはそのまま（ADR-108）。 */
    fun replaceStaged(
        kind: OutputKind,
        relativePath: String,
        content: ByteArray,
    ) {
        val key = "${kind.dirName}/$relativePath"
        synchronized(this) {
            val i = staged.indexOfLast { it.key == key }
            if (i < 0) return
            val e = staged[i]
            staged[i] = Entry(e.kind, e.relativePath, content, e.processorName, e.round, e.dependencies)
        }
    }

    /** 既存の出力に依存を足す（KSP の `associate*`）。今回書いた出力にも、前回から引き継いだ出力にも使える。 */
    fun associate(
        kind: OutputKind,
        relativePath: String,
        extra: Dependencies,
    ) {
        val key = "${kind.dirName}/$relativePath"
        synchronized(this) {
            val i = staged.indexOfLast { it.key == key }
            if (i >= 0) {
                val e = staged[i]
                staged[i] = Entry(e.kind, e.relativePath, e.content, e.processorName, e.round, merge(e.dependencies, extra))
                return
            }
            val e = committed[key] ?: return
            val retained = e.retained
            committed[key] =
                if (retained != null) {
                    val added = record(Entry(kind, relativePath, e.content, e.processorName, e.round, extra))
                    Entry(
                        e.kind,
                        e.relativePath,
                        e.content,
                        e.processorName,
                        e.round,
                        e.dependencies,
                        retained =
                            retained.copy(
                                kind = maxOf(retained.kind, added.kind),
                                sources = if (added.kind == OutputDependencyKind.All) emptySet() else retained.sources + added.sources,
                                externalInputs = retained.externalInputs + added.externalInputs,
                            ),
                    )
                } else {
                    Entry(e.kind, e.relativePath, e.content, e.processorName, e.round, merge(e.dependencies, extra))
                }
        }
    }

    private fun merge(
        a: Dependencies,
        b: Dependencies,
    ): Dependencies {
        fun files(d: Dependencies): List<PsiFile> =
            when (d) {
                is Dependencies.Isolating -> d.files
                is Dependencies.Aggregating -> d.files
                is Dependencies.All -> emptyList()
            }
        val external = (a.externalInputs + b.externalInputs).distinct()
        val base =
            when {
                a is Dependencies.All || b is Dependencies.All -> Dependencies.all
                a is Dependencies.Aggregating || b is Dependencies.Aggregating -> Dependencies.aggregating(files(a) + files(b))
                else -> Dependencies.isolating(files(a) + files(b))
            }
        return base.withExternalInputs(*external.toTypedArray())
    }

    /**
     * ラウンドの Validate と Round Commit。重複は error を出して null を返す（その場合、このラウンドの生成物は staging に書かない）。
     */
    fun validateAndCommit(declarationConflicts: (List<Entry>) -> Boolean = { false }): RoundCommit? {
        val entries = synchronized(this) { staged.toList().also { staged.clear() } }
        val added = mutableListOf<Entry>()
        // 既存ソースとの FQN の衝突（TRM-07）。新しいパスの Kotlin だけ見る（書き直しの検査は下の when が持つ）
        // 同じキーに複数書いたものは、下の when が「同じ出力先」の error にするので、FQN の衝突は見ない
        val duplicatedKeys = entries.groupBy { it.key }.filterValues { it.size > 1 }.keys
        var failed =
            declarationConflicts(entries.filter { it.kind == OutputKind.Kotlin && it.key !in committed && it.key !in duplicatedKeys })
        for ((key, group) in entries.groupBy { it.key }) {
            val processors = group.map { it.processorName }.distinct()
            val previous = committed[key]
            val retained = previous?.retained != null
            when {
                processors.size > 1 -> {
                    failed = true
                    diagnostics.report(
                        Diagnostic.Severity.Error,
                        "異なる Processor が同じ出力先 $key に書いた: ${processors.joinToString(", ")}",
                        processors.first(),
                    )
                }
                group.size > 1 -> {
                    failed = true
                    diagnostics.report(
                        Diagnostic.Severity.Error,
                        "同じ Processor が同じラウンドで $key に ${group.size} 回書いた",
                        processors.single(),
                    )
                }
                retained && processors.size == 1 && previous!!.processorName == processors.single() && group.size == 1 -> {
                    // 前回から引き継いだ出力を、今回の実行で同じ Processor が書いた。同じ内容なら引き継ぎのまま、違えば書き直しを採る
                    if (!previous.content.contentEquals(group.single().content)) added += group.single()
                }
                previous != null && previous.processorName != processors.single() -> {
                    failed = true
                    diagnostics.report(
                        Diagnostic.Severity.Error,
                        "異なる Processor が同じ出力先 $key に書いた: ${previous.processorName}（ラウンド ${previous.round}）, " +
                            "${processors.single()}（ラウンド ${group.single().round}）",
                        processors.single(),
                    )
                }
                previous != null && previous.content.contentEquals(group.single().content) -> {
                    // 後のラウンドで同じ内容を書いたものは何もしない。進捗にも数えない（TRM-05）
                    diagnostics.report(
                        Diagnostic.Severity.Info,
                        "$key はラウンド ${previous.round} と同じ内容なので書き直さない",
                        processors.single(),
                    )
                }
                previous != null -> {
                    failed = true
                    diagnostics.report(
                        Diagnostic.Severity.Error,
                        "同じ Processor が $key をラウンド ${previous.round} と違う内容で書き直した",
                        processors.single(),
                    )
                }
                else -> added += group.single()
            }
        }
        if (failed) return null
        // 決定性のため、書く順もキーの辞書順にする
        for (entry in added.sortedBy { it.key }) {
            val file = File(stagingDir(entry.kind), entry.relativePath)
            file.parentFile.mkdirs()
            file.writeBytes(entry.content)
            committed[entry.key] = entry
        }
        return RoundCommit(added.sortedBy { it.key })
    }

    /**
     * Build Commit: journal → 出力ディレクトリを staging と入れ替える → [afterSwap]（増分キャッシュの保存）→ journal を消す。
     * 出力ディレクトリにあった手置きのファイルは入れ替えで消え、警告を出す（OUT-05）。[knownPrevious] は前回の出力のキーで、
     * これは古い生成物なので警告しない。戻り値は出力の rootDir 相対パス（辞書順）。
     */
    fun buildCommit(
        knownPrevious: Set<String> = emptySet(),
        afterSwap: () -> Unit = {},
    ): List<String> {
        warnStrayFiles(knownPrevious)
        journal.parentFile.mkdirs()
        journal.writeText("commit-start ${unit.name}\n")
        for (kind in OutputKind.entries) {
            val out = outputDir(kind)
            out.deleteRecursively()
            val staging = stagingDir(kind)
            out.parentFile?.mkdirs()
            if (staging.isDirectory && !staging.renameTo(out)) {
                staging.copyRecursively(out, overwrite = true)
                staging.deleteRecursively()
            }
            out.mkdirs()
        }
        afterSwap()
        stagingRoot.deleteRecursively()
        journal.delete()
        return committed.values
            .map { modelPath(File(outputDir(it.kind), it.relativePath)) }
            .sorted()
    }

    /** 出力ディレクトリにある、今回の出力でも前回の出力でもないファイル（手で置かれたもの）を警告する（OUT-05）。 */
    private fun warnStrayFiles(knownPrevious: Set<String>) {
        for (kind in OutputKind.entries) {
            val out = outputDir(kind)
            if (!out.isDirectory) continue
            out
                .walkTopDown()
                .filter { it.isFile }
                .map { "${kind.dirName}/${it.relativeTo(out).invariantSeparatorsPath}" }
                .filter { it !in committed && it !in knownPrevious }
                .sorted()
                .forEach {
                    diagnostics.report(
                        Diagnostic.Severity.Warning,
                        "生成ディレクトリ ${File(out, it.removePrefix(kind.dirName + "/")).relativeTo(rootDir).invariantSeparatorsPath} は " +
                            "analysisCodeGen が作ったものではない（手で置かれたファイル）。出力ディレクトリはタスクが所有するので消す（ADR-014）",
                        null,
                    )
                }
        }
    }

    /** 失敗したとき。staging を捨て、出力ディレクトリは前回のまま（FAIL-01・02）。 */
    fun discard() {
        stagingRoot.deleteRecursively()
    }

    companion object {
        private val DRIVE = Regex("^[A-Za-z]:")

        /** 出力ルートの外を指すパス（`..`、絶対パス、空の区切り）を拒否する。 */
        fun checkRelativePath(path: String): String {
            require(path.isNotEmpty()) { "出力先のパスが空" }
            require(!path.startsWith("/") && !path.startsWith("\\") && !DRIVE.containsMatchIn(path)) {
                "出力ルートの外（絶対パス）には書けない: $path"
            }
            require('\\' !in path) { "パスの区切りは / で書く: $path" }
            val segments = path.split('/')
            require(segments.none { it == ".." }) { "出力ルートの外（..）には書けない: $path" }
            require(segments.none { it.isEmpty() || it == "." }) { "パスに空の区切りや . は使えない: $path" }
            return path
        }

        val OutputKind.dirName: String
            get() =
                when (this) {
                    OutputKind.Kotlin -> "kotlin"
                    OutputKind.Java -> "java"
                    OutputKind.Resource -> "resources"
                }
    }
}
