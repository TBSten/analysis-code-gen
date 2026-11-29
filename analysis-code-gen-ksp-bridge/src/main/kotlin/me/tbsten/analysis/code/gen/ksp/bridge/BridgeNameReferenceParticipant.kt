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

    private fun startScan(reader: IncrementalInputs) {
        scan =
            java.util.concurrent.CompletableFuture.supplyAsync {
                val paths = reader.sources.toList()
                val names = arrayOfNulls<FileNames>(paths.size)
                java.util.stream.IntStream
                    .range(0, paths.size)
                    .parallel()
                    .forEach { i -> names[i] = FileNames.of(paths[i], reader.read(paths[i]).orEmpty()) }
                // 元の並び（sources の順）を保つ
                paths.indices.associateTo(LinkedHashMap()) { i -> paths[i] to names[i]!! }
            }
    }

    override fun load(
        stateDir: File,
        inputs: IncrementalInputs,
    ) {
        previous = readState(File(stateDir, STATE_FILE))
        startScan(inputs)
    }

    override fun expandDirtyFiles(
        changed: Set<String>,
        removed: Set<String>,
    ): Set<String>? {
        val before = previous ?: return null
        val seeds = changed + removed
        // 前回も今回も無いファイル（たとえば Scope の外）の名前は無視する
        val seedNames = linkedSetOf<String>()
        for (path in seeds) {
            val old = before[path]
            val now = current[path]
            if (old?.usesOperators == true || now?.usesOperators == true) return null
            old?.let { seedNames += it.declared }
            now?.let { seedNames += it.declared }
        }
        val dirty = linkedSetOf<String>()
        val known = linkedSetOf<String>().apply { addAll(seedNames) }
        var frontier: Set<String> = seedNames
        // dirty になったファイルが宣言する名前を書いているファイルも dirty にする、を新しい名前が出なくなるまで繰り返す
        while (frontier.isNotEmpty()) {
            val discovered = linkedSetOf<String>()
            for ((path, now) in current) {
                if (path in seeds || path in dirty) continue
                val old = before[path]
                if (now.mentioned.any { it in frontier } || old?.mentioned?.any { it in frontier } == true) {
                    dirty += path
                    discovered += now.declared
                    old?.let { discovered += it.declared }
                }
            }
            frontier = discovered - known
            known += frontier
        }
        return dirty
    }

    override fun save(stateDir: File) {
        stateDir.mkdirs()
        val tmp = File(stateDir, "$STATE_FILE.tmp")
        tmp.writeText(
            buildString {
                appendLine(FORMAT)
                for ((path, names) in current.toSortedMap()) {
                    appendLine(
                        listOf(
                            path,
                            if (names.usesOperators) "1" else "0",
                            names.declared.sorted().joinToString(","),
                            names.mentioned.sorted().joinToString(","),
                        ).joinToString("\t"),
                    )
                }
            },
        )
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
                )
        }
    }

    /** 1 ファイルが宣言する名前・書いている名前。 */
    internal class FileNames(
        val declared: Set<String>,
        val mentioned: Set<String>,
        val usesOperators: Boolean,
    ) {
        companion object {
            fun of(
                path: String,
                text: String,
            ): FileNames {
                val code = stripCommentsAndLiterals(text)
                val mentioned = IDENTIFIER.findAll(text).map { it.value }.toSet() - KEYWORDS
                val declared = linkedSetOf<String>()
                TYPE_DECLARATION.findAll(code).forEach { declared += it.groupValues[2] }
                if (path.endsWith(".kt") || path.endsWith(".kts")) {
                    topLevel(code).let { top ->
                        FUNCTION_DECLARATION.findAll(top).forEach { declared += it.groupValues[1] }
                        PROPERTY_DECLARATION.findAll(top).forEach { declared += it.groupValues[1] }
                    }
                }
                return FileNames(declared - KEYWORDS, mentioned, OPERATOR.containsMatchIn(code))
            }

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
        const val FORMAT = "acg-bridge-names-1"

        val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")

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
