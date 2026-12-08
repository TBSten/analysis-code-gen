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
 * トップレベル関数・プロパティのファサード（`XxxKt`）は、クラス名ではなく中のメンバーの名前で追う（ADR-171）。
 * ファサードの形が読めないとき・メンバーの差で説明できない変更（宣言の ProtoBuf だけが変わった）のときは追えないので、全件処理にする。
 */
@InternalAnalysisCodegenApi
public object ProjectClassChange {
    /** ファサードのメンバー・メタデータの記録の印（クラスのキーの後ろに付ける）。 */
    private const val DETAIL = "\u0001"
    private const val MEMBER = "${DETAIL}m/"
    private const val NAME = "${DETAIL}n/"
    private const val SIGNATURE = "${DETAIL}d1"

    /**
     * [entries] の `.class` を `<要素のキー>!/<クラスのパス>` → ハッシュにする。
     * ファサードのクラスには、メンバーごとの形・メタデータの名前・宣言のハッシュも `<クラスのキー>\u0001…` として足す（ADR-171）。
     */
    public fun classHashes(entries: Map<String, File>): Map<String, String> {
        val result = sortedMapOf<String, String>()
        for ((key, entry) in entries) {
            forEachClass(entry) { path, bytes ->
                val classKey = "$key!/$path"
                result[classKey] = Hashes.of(bytes)
                FacadeShape.parseOrNull(bytes)?.let { shape ->
                    shape.members.forEach { (member, hash) -> result["$classKey$MEMBER$member"] = hash }
                    shape.d2.forEach { name -> result["$classKey$NAME$name"] = "" }
                    result["$classKey$SIGNATURE"] = shape.d1
                }
            }
        }
        return result
    }

    /**
     * 変わったクラスの影響を受ける名前（単純名）。追えない変更なら null。
     * 変わったクラスが無ければ空。[entries] は今回のクラスパス要素。
     */
    public fun affectedNames(
        previous: Map<String, String>,
        current: Map<String, String>,
        entries: Map<String, File>,
    ): Set<String>? {
        val changedKeys = (previous.keys + current.keys).filter { previous[it] != current[it] }.toSet()
        if (changedKeys.isEmpty()) return emptySet()
        // ファサードの詳細（メンバー・名前・宣言）の差は、クラスのキーごとにまとめて、クラス自身の変更として扱う
        val detailChanges = changedKeys.filter { DETAIL in it }.groupBy { it.substringBefore(DETAIL) }
        val changedByEntry = changedKeys.filter { DETAIL !in it }.groupBy({ it.substringBefore("!/") }, { it.substringAfter("!/") })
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
                val classKey = "$entryKey!/$internal.class"
                val facade = isFacade(classKey, previous, current)
                if (facade) {
                    // ⭐️ ファサードはクラス名でなくメンバーの名前で追う（ADR-171）。ファイル名由来の `XxxKt` は Java から呼ぶ側が書く
                    names += simple
                    val details = detailChanges[classKey].orEmpty()
                    if (!addFacadeNames(classKey, classKey in changedKeys, details, previous, current, names)) return null
                    continue
                }
                if (simple.endsWith("Kt") && '$' !in simple) return null
                simple.split('$').filter { it.isNotEmpty() && !it.all(Char::isDigit) }.forEach { names += it }
            }
        }
        return names
    }

    /** [classKey] がファサード（前か今回の記録に詳細がある）か。 */
    private fun isFacade(
        classKey: String,
        previous: Map<String, String>,
        current: Map<String, String>,
    ): Boolean = current.containsKey("$classKey$SIGNATURE") || previous.containsKey("$classKey$SIGNATURE")

    /**
     * ファサード 1 つぶんの影響を受ける名前を [into] に足す。追えなければ null。
     * [directlyChanged] なら差のあったメンバー・名前だけ、ほかのクラスを参照して巻き込まれただけなら全メンバーの名前。
     * 追えない（宣言の ProtoBuf だけが変わった）ときは false。
     */
    private fun addFacadeNames(
        classKey: String,
        directlyChanged: Boolean,
        detailChanges: List<String>,
        previous: Map<String, String>,
        current: Map<String, String>,
        into: MutableSet<String>,
    ): Boolean {
        fun memberName(key: String): String = key.substringAfter(MEMBER).substringBefore('\t').substringAfter(':')

        fun addMember(rawName: String) {
            into += rawName
            // プロパティのアクセサ（getFoo・setFoo・isFoo）は、ソースには foo と書かれる
            for (prefix in listOf("get", "set", "is")) {
                if (rawName.startsWith(prefix) && rawName.length > prefix.length && rawName[prefix.length].isUpperCase()) {
                    into += rawName.substring(prefix.length).replaceFirstChar { it.lowercaseChar() }
                }
            }
        }
        if (!directlyChanged) {
            // 巻き込まれただけ: 今回のメンバーすべて（名前を指す側が書くもの）を対象にする
            (current.keys + previous.keys)
                .filter { it.startsWith("$classKey$MEMBER") }
                .forEach { addMember(memberName(it)) }
            return true
        }
        var explained = false
        for (key in detailChanges) {
            when {
                MEMBER in key -> {
                    addMember(memberName(key))
                    explained = true
                }
                NAME in key -> {
                    into += key.substringAfter(NAME)
                    explained = true
                }
            }
        }
        val signatureChanged = detailChanges.any { it.endsWith(SIGNATURE) }
        // 宣言の ProtoBuf だけ変わった（可視性・typealias の中身など）は、名前では追えない
        // ファサードがなくなった・新しくできたときは、片側に詳細が無いので、メンバー・名前の差がそのまま全部の増減になる
        return !(signatureChanged && !explained)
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
