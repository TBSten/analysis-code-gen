@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.incremental

import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/** ファイル・ディレクトリの内容のハッシュ（SHA-256 の 16 進）。増分処理の入力スナップショットに使う（ADR-015）。 */
@InternalAnalysisCodegenApi
public object Hashes {
    private val fileMemo = ConcurrentHashMap<String, String>()

    public fun of(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    public fun of(text: String): String = of(text.toByteArray(Charsets.UTF_8))

    /** ファイルの内容のハッシュ。同じプロセスの中では（パス・サイズ・更新時刻）が同じなら再計算しない。無ければ空文字。 */
    public fun ofFile(file: File): String {
        if (!file.isFile) return ""
        val key = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
        return fileMemo.getOrPut(key) { of(file.readBytes()) }
    }

    /** クラスパスの 1 要素（JAR・クラスのディレクトリ）の内容のハッシュ。無ければ空文字。 */
    public fun ofEntry(entry: File): String =
        when {
            entry.isFile -> ofFile(entry)
            entry.isDirectory -> {
                val digest = MessageDigest.getInstance("SHA-256")
                entry
                    .walkTopDown()
                    .filter { it.isFile }
                    // ⭐️ 相対パスは 1 回だけ求める（比較のたびに求めると、ファイルの多いディレクトリで遅い。ACG-86）
                    .map { it to it.relativeTo(entry).invariantSeparatorsPath }
                    .sortedBy { (_, relative) -> relative }
                    .forEach { (file, relative) ->
                        digest.update(relative.toByteArray())
                        digest.update(ofFile(file).toByteArray())
                    }
                hex(digest.digest())
            }
            else -> ""
        }

    /** 複数の文字列を区切って 1 つのハッシュにする。 */
    public fun combine(parts: Iterable<String>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach {
            digest.update(it.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        return hex(digest.digest())
    }

    // ⭐️ 1 バイトごとに文字列を作らない（ファイルごとに呼ばれ、1,000 ファイルで確保が目立つ。ACG-86）
    private fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0f]
        }
        return String(chars)
    }
}

/**
 * プロジェクト内の依存（別モジュールの出力）が変わったとき、影響を受けるソースを名前の参照で絞る（ADR-075、INC-16）。
 *
 * クラスのハッシュの差から、変わった・増えた・消えたクラスを求める。そのクラスを（同じクラスパス要素の中で）参照するクラスも
 * 影響を受けるものとして広げ、その単純名をソースが名前として書いていれば dirty にする。
 * トップレベル関数・プロパティのファサード（`XxxKt`）が変わったときは名前を追えないので、全件処理にする。
 */
@InternalAnalysisCodegenApi
public object ProjectClassChange {
    /** [entries] の `.class` を `<要素のキー>!/<クラスのパス>` → ハッシュにする。 */
    public fun classHashes(entries: Map<String, File>): Map<String, String> {
        val result = sortedMapOf<String, String>()
        for ((key, entry) in entries) {
            forEachClass(entry) { path, bytes -> result["$key!/$path"] = Hashes.of(bytes) }
        }
        return result
    }

    /**
     * 変わったクラスの影響を受ける名前（単純名）。追えない変更（ファサードなど）なら null。
     * 変わったクラスが無ければ空。[entries] は今回のクラスパス要素。
     */
    public fun affectedNames(
        previous: Map<String, String>,
        current: Map<String, String>,
        entries: Map<String, File>,
    ): Set<String>? {
        val changedKeys = (previous.keys + current.keys).filter { previous[it] != current[it] }
        if (changedKeys.isEmpty()) return emptySet()
        val changedByEntry = changedKeys.groupBy({ it.substringBefore("!/") }, { it.substringAfter("!/") })
        val names = linkedSetOf<String>()
        for ((entryKey, classPaths) in changedByEntry) {
            val tainted = linkedSetOf<String>() // 内部名（com/lib/Base$Inner）
            classPaths.forEach { tainted += it.removeSuffix(".class") }
            // 同じ要素の中で、変わったクラスを参照するクラスを広げる（継承・メンバーの型・呼び出し）
            val entry = entries[entryKey]
            if (entry != null && entry.exists()) {
                val contents = linkedMapOf<String, String>()
                forEachClass(entry) { path, bytes -> contents[path.removeSuffix(".class")] = String(bytes, Charsets.ISO_8859_1) }
                var frontier: Set<String> = tainted.toSet()
                while (frontier.isNotEmpty()) {
                    val next = linkedSetOf<String>()
                    for ((internal, text) in contents) {
                        if (internal in tainted) continue
                        if (frontier.any { text.contains(it) }) next += internal
                    }
                    tainted += next
                    frontier = next
                }
            }
            for (internal in tainted) {
                val simple = internal.substringAfterLast('/')
                if (simple.endsWith("Kt") && '$' !in simple) return null
                simple.split('$').filter { it.isNotEmpty() && !it.all(Char::isDigit) }.forEach { names += it }
            }
        }
        return names
    }

    /** [text] が [names] のどれかを識別子として書いているか。 */
    public fun mentions(
        text: String,
        names: Set<String>,
    ): Boolean {
        if (names.isEmpty()) return false
        var i = 0
        val n = text.length
        while (i < n) {
            if (Character.isJavaIdentifierStart(text[i])) {
                var j = i + 1
                while (j < n && Character.isJavaIdentifierPart(text[j])) j++
                if (text.substring(i, j) in names) return true
                i = j
            } else {
                i++
            }
        }
        return false
    }

    private fun forEachClass(
        entry: File,
        action: (path: String, bytes: ByteArray) -> Unit,
    ) {
        when {
            entry.isDirectory ->
                entry
                    .walkTopDown()
                    .filter { it.isFile && it.name.endsWith(".class") && it.name != "module-info.class" }
                    .sortedBy { it.relativeTo(entry).invariantSeparatorsPath }
                    .forEach { action(it.relativeTo(entry).invariantSeparatorsPath, it.readBytes()) }
            entry.isFile ->
                runCatching {
                    ZipFile(entry).use { zip ->
                        zip
                            .entries()
                            .asSequence()
                            .filter {
                                !it.isDirectory &&
                                    it.name.endsWith(".class") &&
                                    !it.name.startsWith("META-INF/") &&
                                    it.name != "module-info.class"
                            }.sortedBy { it.name }
                            .forEach { e -> action(e.name, zip.getInputStream(e).use { it.readBytes() }) }
                    }
                }
        }
    }
}
