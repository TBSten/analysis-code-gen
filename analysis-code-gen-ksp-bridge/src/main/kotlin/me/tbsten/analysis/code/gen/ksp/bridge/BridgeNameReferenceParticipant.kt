@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.ksp.bridge

import me.tbsten.analysis.code.gen.engine.spi.IncrementalInputs
import me.tbsten.analysis.code.gen.engine.spi.IncrementalParticipant
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File

/**
 * KSP の Lookup 追跡の代わりに、ソースが書いている名前を使って「どのファイルがどのファイルに依存するか」を追う（ADR-088）。
 *
 * KSP は型の解決のたびに（ファイル、名前）の組を記録する。それは Kotlin のコンパイラの Lookup 記録を前提にしていて、Standalone の
 * 解析環境では取れない。ここでは次の保守的な近似を使う。
 * - 各ファイルについて「宣言する名前」（クラス・interface・object・typealias の名前と、トップレベルの関数・プロパティの名前）と
 *   「書いている名前」（識別子の集合）を記録する
 * - 変わった（増えた・消えた）ファイルの宣言する名前を書いているファイルは dirty。dirty になったファイルが宣言する名前を書いている
 *   ファイルも dirty（KSP の DirtinessPropagator と同じく、閉包になるまで広げる）
 * - メンバーの名前は広げない。他のファイルのメンバーに触れるには、その型かトップレベルの関数を名前で書く必要があるため
 * - 名前を書かずに呼ばれる演算子の規約（`operator`）を使うファイルが変わったときは、追えないので全件処理にする
 *
 * KSP2 と同じ dirty の集合にする（BINC-03）には、記録を名前（scope + name）の単位まで細かくする必要がある。ここは「正しい」が目的。
 */
internal class BridgeNameReferenceParticipant : IncrementalParticipant {
    private var previous: Map<String, FileNames>? = null

    /**
     * 今回の全ソースの名前。ラウンドの処理と重ねるため、[load] で別スレッドの計算を始める（ACG-86）。
     * 結果が要る [expandDirtyFiles]・[save] で待つ。ファイルごとの結果は他に依存しないので、順番や並列の度合いで変わらない。
     */
    private var scan: java.util.concurrent.CompletableFuture<Map<String, FileNames>>? = null

    private val current: Map<String, FileNames>
        get() =
            try {
                scan?.join() ?: emptyMap()
            } catch (e: java.util.concurrent.CompletionException) {
                throw e.cause ?: e
            }

    /**
     * 全ソースの名前を求める。前回の記録と内容の指紋が同じファイルは、読み直しも名前の抽出もせず前回の記録を使う（ACG-86）。
     * 指紋はエンジンが入力の記録に使うハッシュ（[IncrementalInputs.hashOf]）。ファイルごとの結果は他に依存しない。
     *
     * 1 本のスレッドで順に処理する。並列にすると 1,000 ファイルで ForkJoin のタスクと各スレッドの割り当て領域が増え、
     * ピークヒープ（MEM-03）が KSP2 より大きくなった。1 ファイル 数十 µs なので、ラウンドの処理と重ねるだけで十分。
     */
    private fun scanAll(
        reader: IncrementalInputs,
        before: Map<String, FileNames>?,
    ): Map<String, FileNames> {
        val intern = HashMap<String, String>(1024)
        val result = LinkedHashMap<String, FileNames>(reader.sources.size * 2)
        for (path in reader.sources) {
            val hash = reader.hashOf(path)
            val old = before?.get(path)
            result[path] =
                if (old != null && hash != null && old.fingerprint == hash) {
                    old
                } else {
                    val text = reader.read(path).orEmpty()
                    FileNames.of(path, text, hash ?: FileNames.fingerprintOf(text), intern)
                }
        }
        return result
    }

    private fun startScan(
        inputs: IncrementalInputs,
        before: Map<String, FileNames>?,
    ): java.util.concurrent.CompletableFuture<Map<String, FileNames>> {
        val future = java.util.concurrent.CompletableFuture<Map<String, FileNames>>()
        Thread({
            try {
                future.complete(scanAll(inputs, before))
            } catch (e: Throwable) {
                future.completeExceptionally(e)
            }
        }, "acg-bridge-name-scan").apply { isDaemon = true }.start()
        return future
    }

    override fun load(
        stateDir: File,
        inputs: IncrementalInputs,
    ) {
        val before = readState(File(stateDir, STATE_FILE))
        previous = before
        // ラウンドの処理と重ねるため、別スレッドで始める
        scan = startScan(inputs, before)
    }

    override fun expandDirtyFiles(
        changed: Set<String>,
        removed: Set<String>,
    ): Set<String>? {
        val before = previous ?: return null
        val seeds = changed + removed
        val current = current
        // 前回も今回も無いファイル（たとえば Scope の外）の名前は無視する
        val seedNames = linkedSetOf<String>()
        for (path in seeds) {
            val old = before[path]
            val now = current[path]
            if (old?.usesOperators == true || now?.usesOperators == true) return null
            old?.let { seedNames += it.declared }
            now?.let { seedNames += it.declared }
        }
        // 名前 → その名前を書いているファイル（今回・前回のどちらでも）。閉包を、全ファイルを何度も走査せず、名前ごとの幅優先でたどるため（ACG-86）
        val mentionedBy = HashMap<String, MutableList<String>>()
        for ((path, now) in current) {
            if (path in seeds) continue
            for (name in now.mentioned) mentionedBy.getOrPut(name) { ArrayList(2) }.add(path)
            before[path]?.mentioned?.forEach { name ->
                if (name !in now.mentioned) mentionedBy.getOrPut(name) { ArrayList(2) }.add(path)
            }
        }
        val dirty = linkedSetOf<String>()
        val known = HashSet<String>(seedNames)
        val queue = ArrayDeque(seedNames)
        // dirty になったファイルが宣言する名前を書いているファイルも dirty にする、を新しい名前が出なくなるまで繰り返す
        while (queue.isNotEmpty()) {
            val name = queue.removeFirst()
            for (path in mentionedBy[name].orEmpty()) {
                if (!dirty.add(path)) continue
                val discovered = current.getValue(path).declared + before[path]?.declared.orEmpty()
                for (next in discovered) if (known.add(next)) queue.addLast(next)
            }
        }
        return dirty
    }

    override fun save(stateDir: File) {
        stateDir.mkdirs()
        val tmp = File(stateDir, "$STATE_FILE.tmp")
        // ⭐️ 全ファイル分を 1 つの文字列に組み立てず、書きながら出す（1,000 ファイルで 1 ビルドに数十 MB の確保が減る。MEM-03、ACG-86）
        tmp.bufferedWriter().use { out ->
            out.appendLine(FORMAT)
            for ((path, names) in current.toSortedMap()) {
                out.append(path).append('\t')
                out.append(if (names.usesOperators) "1" else "0").append('\t')
                names.declared.sorted().joinTo(out, ",")
                out.append('\t')
                names.mentioned.sorted().joinTo(out, ",")
                out.append('\t').append(names.fingerprint)
                out.appendLine()
            }
        }
        java.nio.file.Files.move(
            tmp.toPath(),
            File(stateDir, STATE_FILE).toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private fun readState(file: File): Map<String, FileNames>? {
        if (!file.isFile) return null
        val lines = runCatching { file.readLines() }.getOrNull() ?: return null
        if (lines.firstOrNull() != FORMAT) return null
        return lines.drop(1).filter { it.isNotEmpty() }.associate { line ->
            val cols = line.split('\t')
            cols[0] to
                FileNames(
                    declared =
                        cols
                            .getOrElse(2) { "" }
                            .split(',')
                            .filter { it.isNotEmpty() }
                            .toSet(),
                    mentioned =
                        cols
                            .getOrElse(3) { "" }
                            .split(',')
                            .filter { it.isNotEmpty() }
                            .toSet(),
                    usesOperators = cols.getOrElse(1) { "0" } == "1",
                    fingerprint = cols.getOrElse(4) { "" },
                )
        }
    }

    /** 1 ファイルが宣言する名前・書いている名前。 */
    internal class FileNames(
        val declared: Set<String>,
        val mentioned: Set<String>,
        val usesOperators: Boolean,
        /** ソースの内容の指紋。前回と同じなら名前を抽出し直さない。 */
        val fingerprint: String,
    ) {
        companion object {
            fun fingerprintOf(text: String): String =
                java.security.MessageDigest
                    .getInstance("SHA-1")
                    .digest(text.toByteArray(Charsets.UTF_8))
                    .let {
                        java.util.HexFormat
                            .of()
                            .formatHex(it)
                    }

            fun of(
                path: String,
                text: String,
                fingerprint: String,
                intern: MutableMap<String, String> = HashMap(),
            ): FileNames {
                val code = stripCommentsAndLiterals(text)
                val mentioned = identifiers(text, intern)
                val declared = linkedSetOf<String>()
                TYPE_DECLARATION.findAll(code).forEach { declared += intern.intern(it.groupValues[2]) }
                if (path.endsWith(".kt") || path.endsWith(".kts")) {
                    topLevel(code).let { top ->
                        FUNCTION_DECLARATION.findAll(top).forEach { declared += intern.intern(it.groupValues[1]) }
                        PROPERTY_DECLARATION.findAll(top).forEach { declared += intern.intern(it.groupValues[1]) }
                    }
                }
                declared.removeAll(KEYWORDS)
                return FileNames(declared, mentioned, OPERATOR.containsMatchIn(code), fingerprint)
            }

            private fun MutableMap<String, String>.intern(value: String): String = getOrPut(value) { value }

            /**
             * 書いている識別子（`[A-Za-z_][A-Za-z0-9_]*`）の集合。キーワードは除く。
             * 正規表現の findAll は識別子 1 個ごとに MatchResult と文字列を作るので、手で走査し、文字列は [intern] で共有する。
             * 同じ識別子は多くのファイルに出る（型名・パッケージ名）ので、記録の保持量（MEM-03）も減る。
             */
            private fun identifiers(
                text: String,
                intern: MutableMap<String, String>,
            ): Set<String> {
                val result = HashSet<String>()
                val n = text.length
                var i = 0
                while (i < n) {
                    val c = text[i]
                    if (isIdentifierStart(c)) {
                        var j = i + 1
                        while (j < n && isIdentifierPart(text[j])) j++
                        val name = text.substring(i, j)
                        if (name !in KEYWORDS) result += intern.intern(name)
                        i = j
                    } else {
                        i++
                    }
                }
                return result
            }

            private fun isIdentifierStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_'

            private fun isIdentifierPart(c: Char): Boolean = isIdentifierStart(c) || c in '0'..'9'

            /** コメントと文字列・文字リテラルの中身を空白にする（改行は残す）。 */
            private fun stripCommentsAndLiterals(text: String): String {
                val out = StringBuilder(text.length)
                var i = 0
                while (i < text.length) {
                    val c = text[i]
                    val next = text.getOrNull(i + 1)
                    when {
                        c == '/' && next == '/' -> {
                            while (i < text.length && text[i] != '\n') i++
                        }
                        c == '/' && next == '*' -> {
                            i += 2
                            while (i < text.length && !(text[i] == '*' && text.getOrNull(i + 1) == '/')) {
                                if (text[i] == '\n') out.append('\n')
                                i++
                            }
                            i += 2
                        }
                        c == '"' && text.startsWith("\"\"\"", i) -> {
                            i += 3
                            while (i < text.length && !text.startsWith("\"\"\"", i)) {
                                if (text[i] == '\n') out.append('\n')
                                i++
                            }
                            i += 3
                            out.append("\"\"")
                        }
                        c == '"' || c == '\'' -> {
                            i++
                            while (i < text.length && text[i] != c && text[i] != '\n') {
                                if (text[i] == '\\') i++
                                i++
                            }
                            i++
                            out.append(c).append(c)
                        }
                        else -> {
                            out.append(c)
                            i++
                        }
                    }
                }
                return out.toString()
            }

            /** `{ }` と `( )` の中身を除いた、深さ 0 の部分だけを返す。トップレベルの関数・プロパティの宣言を拾うために使う。 */
            private fun topLevel(code: String): String {
                val out = StringBuilder(code.length)
                var braces = 0
                var parens = 0
                for (c in code) {
                    when (c) {
                        '{' -> {
                            if (braces == 0 && parens == 0) out.append(' ')
                            braces++
                        }
                        '}' -> {
                            braces = (braces - 1).coerceAtLeast(0)
                            if (braces == 0 && parens == 0) out.append(' ')
                        }
                        '(' -> {
                            if (braces == 0 && parens == 0) out.append('(')
                            parens++
                        }
                        ')' -> {
                            parens = (parens - 1).coerceAtLeast(0)
                            if (braces == 0 && parens == 0) out.append(")")
                        }
                        else -> if (braces == 0 && parens == 0) out.append(c)
                    }
                }
                return out.toString()
            }
        }
    }

    private companion object {
        const val STATE_FILE = "name-references.tsv"
        const val FORMAT = "acg-bridge-names-3"

        /** `class` `interface` `object` `typealias`（Kotlin）、`enum` `record` `@interface`（Java）の名前。 */
        val TYPE_DECLARATION = Regex("""\b(class|interface|object|typealias|enum|record)\s+([A-Za-z_][A-Za-z0-9_]*)""")

        /** トップレベルの `fun <T> Receiver.name(`。 */
        val FUNCTION_DECLARATION = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?,*\s]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

        /** トップレベルの `val|var <T> Receiver.name`。 */
        val PROPERTY_DECLARATION = Regex("""\b(?:val|var)\s+(?:<[^>]*>\s*)?(?:[\w.<>?,*\s]+\.)?([A-Za-z_][A-Za-z0-9_]*)\s*[:=\n]""")

        /** 名前を書かずに呼ばれる規約のもと。 */
        val OPERATOR = Regex("""\boperator\b""")

        val KEYWORDS =
            setOf(
                "class",
                "interface",
                "object",
                "typealias",
                "enum",
                "record",
                "fun",
                "val",
                "var",
                "package",
                "import",
                "public",
                "private",
                "internal",
                "protected",
                "open",
                "abstract",
                "final",
                "sealed",
                "data",
                "override",
                "return",
                "if",
                "else",
                "when",
                "for",
                "while",
                "do",
                "in",
                "is",
                "as",
                "this",
                "super",
                "null",
                "true",
                "false",
                "by",
                "constructor",
                "companion",
                "inner",
                "lateinit",
                "const",
                "suspend",
                "inline",
                "annotation",
                "where",
                "static",
                "void",
            )
    }
}
