package me.tbsten.analysis.code.gen.differential

/**
 * 比べる前に本質的でない差を消す（pbt-differential-design.md 3.3、ADR-023）。
 *
 * 規則は [rules] の順に当てる。既定（[default]）は次の 7 つ（3 と 4 の間に [NormalizationRules.unorderedSets]（ADR-099・172）が入る）:
 * 1. [NormalizationRules.stripRoots]: 実行ごとの絶対パス（作業ディレクトリなど）を `<ROOT>` に、区切りを `/` にする
 * 2. [NormalizationRules.newlines]: 改行を LF に、行末の空白を消し、末尾の空行を 1 つの改行にまとめる
 * 3. [NormalizationRules.embeddedValues]: 生成日時・識別ハッシュ・所要時間などの埋め込み値をプレースホルダにする（生成物と診断の文言。規則を足せる）
 * 4. [NormalizationRules.stackFrames]: 診断の stack trace のうち、KSP2・Bridge・エンジン・テスト基盤の frame（実行系ごとに違う）を消す
 * 5. [NormalizationRules.diagnosticLocations]: 診断の位置を `相対パス:行` にする（列は捨てる）
 * 6. [NormalizationRules.sort]: ファイルをパスで、診断を（位置・重さ・文言）で並べる
 *
 * 消さないもの（XD-16 で確かめる）: ファイルの有無・中身の文字（行頭のインデントを含む）・出力の種類（kotlin / java / resources）・
 * 成否・診断の重さ・文言・行番号・ラウンドの区切り・Processor（と、その依存ライブラリ）自身の frame。
 */
public class Normalizer(public val rules: List<NormalizationRule>) {
    public fun normalize(output: RunOutput): RunOutput = rules.fold(output) { acc, rule -> rule.apply(acc) }

    public companion object {
        /** 既定の規則。[embedded] に Processor ごとの埋め込み値の規則を足せる。 */
        public fun default(embedded: List<EmbeddedValueRule> = EmbeddedValueRule.defaults): Normalizer =
            Normalizer(
                listOf(
                    NormalizationRules.stripRoots,
                    NormalizationRules.newlines,
                    NormalizationRules.embeddedValues(embedded),
                    NormalizationRules.unorderedSets,
                    NormalizationRules.stackFrames,
                    NormalizationRules.diagnosticLocations,
                    NormalizationRules.sort,
                ),
            )
    }
}

/** 正規化の規則 1 つ。 */
public interface NormalizationRule {
    public val name: String

    public fun apply(output: RunOutput): RunOutput
}

/**
 * 生成物に埋め込まれる値（生成日時・版など）を [placeholder] に置き換える規則。
 * [processorId] が null の規則はすべての出力に、そうでなければ同じ id の Processor を含む入力だけに当てる想定（今は全部に当てる）。
 */
public data class EmbeddedValueRule(
    val name: String,
    val pattern: Regex,
    val placeholder: String,
    val processorId: String? = null,
) {
    public companion object {
        /**
         * 既定の規則。`@Generated(date = "…")`（javax / jakarta）の日時と、Object の識別ハッシュ（`Foo@1a2b3c4d`・10 進の `Foo@2004588756`）、「in 2.96s」の所要時間。
         * 対象 Processor（ADR-019）で見つけた埋め込み値はこれだけ。見つけたら足し、ADR-023・095 に追記する。
         */
        public val defaults: List<EmbeddedValueRule> =
            listOf(
                EmbeddedValueRule(
                    name = "generated-date",
                    pattern =
                        Regex(
                            """(@(?:javax\.annotation(?:\.processing)?\.|jakarta\.annotation\.)?Generated\([^)]*?date\s*=\s*)"[^"]*"""",
                        ),
                    placeholder = "$1\"<DATE>\"",
                ),
                // `Foo@1a2b3c4d`（toString を持たない Object の識別ハッシュ）。実行のたびに変わる。数字を 1 文字以上含む 5〜8 桁の 16 進数だけ
                EmbeddedValueRule(
                    name = "identity-hash",
                    pattern = Regex("""(?<=[\w$>])@(?=[0-9a-f]{0,7}\d)[0-9a-f]{5,8}\b"""),
                    placeholder = "@<HASH>",
                ),
                // `Constructor@2004588756`（kotlin-inject の dumpGraph が出す、`hashCode()` を 10 進で書いた識別ハッシュ）。実行のたびに変わる。
                // 6 桁以上の数字だけ（`@Inject` のような名前や、`user@example` は対象にしない。ADR-162）
                EmbeddedValueRule(
                    name = "identity-hash-decimal",
                    pattern = Regex("""(?<=[A-Za-z_$>])@\d{6,10}\b"""),
                    placeholder = "@<HASH>",
                ),
                // `Koin Configuration Check done in 2.96s` のような「in <所要時間>」。実行のたびに変わる
                EmbeddedValueRule(
                    name = "elapsed-time",
                    pattern = Regex("""(?<=\bin )\d+(?:\.\d+)?\s?(?:ms|µs|us|ns|s|sec|seconds)\b"""),
                    placeholder = "<TIME>",
                ),
            )
    }
}

/** 既定の規則の実体。単体でも使える（XD-16 のテストが 1 つずつ確かめる）。 */
public object NormalizationRules {
    public const val ROOT: String = "<ROOT>"

    public val stripRoots: NormalizationRule =
        rule("stripRoots") { out ->
            // 長いパスから置き換える（親ディレクトリが先に消えて子が残らないように）
            val roots =
                out.roots
                    .flatMap { listOf(it, it.replace('\\', '/')) }
                    .map { it.trimEnd('/', '\\') }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .sortedByDescending { it.length }

            fun String.strip(): String {
                var s = this
                for (root in roots) {
                    s = s.replace("file://$root", ROOT).replace(root, ROOT)
                }
                return s
            }
            out.copy(
                files = out.files.entries.associate { (k, v) -> k.replace('\\', '/').strip() to v.strip() },
                diagnostics =
                    out.diagnostics.map { d ->
                        d.copy(message = d.message.strip(), location = d.location?.strip()?.replace('\\', '/'))
                    },
                rounds = out.rounds?.map { r -> r.copy(generatedFiles = r.generatedFiles.map { it.replace('\\', '/').strip() }) },
                roots = emptyList(),
            )
        }

    public val newlines: NormalizationRule =
        rule("newlines") { out ->
            out.copy(
                files = out.files.mapValues { (_, v) -> normalizeText(v) },
                diagnostics = out.diagnostics.map { it.copy(message = normalizeText(it.message).trimEnd('\n')) },
            )
        }

    public fun embeddedValues(rules: List<EmbeddedValueRule>): NormalizationRule =
        rule("embeddedValues") { out ->
            fun String.embed() = rules.fold(this) { acc, r -> r.pattern.replace(acc, r.placeholder) }
            // Logger の文言にも埋め込み値は出る（data class の toString に含まれる Object の識別ハッシュなど）
            out.copy(
                files = out.files.mapValues { (_, v) -> v.embed() },
                diagnostics = out.diagnostics.map { it.copy(message = it.message.embed()) },
            )
        }

    /**
     * 集合として使われる Processor 自身のメタデータの並びを揃える（ADR-099）。今は Koin Annotations の
     * `@MetaApplication(…, configurations=["a","b"])` の並びと、`KoinMeta-*.kt` の `@MetaDefinition` の行（と続くクラスの行）の並び（ADR-172）。
     * KSP2 はソースを OS のディレクトリの並び（KMP は SourceSet の並び。葉が先）で列挙し、Bridge はパス順（ADR-061）で列挙するので、
     * Processor が見つけた順に書くこの一覧の並びは実行系・環境で変わる。一覧は集合なので、並びは利用者から見て本質ではない。
     * 要素の中身・数は消さない。
     */
    public val unorderedSets: NormalizationRule =
        rule("unorderedSets") { out ->
            out.copy(
                files =
                    out.files.mapValues { (path, v) ->
                        if (path.endsWith(".kt")) {
                            sortMetaDefinitions(META_APPLICATION.replace(v) { m -> sortedList(m) })
                        } else {
                            v
                        }
                    },
            )
        }

    private val META_APPLICATION = Regex("""(@MetaApplication\([^\n]*?configurations=\[)([^\]\n]*)(\])""")

    private const val META_DEFINITION_PREFIX = "@MetaDefinition("

    /**
     * Koin の `KoinMeta-*.kt` で、`@MetaDefinition(…)` の行と続くクラスの行の連なりを「2 行の組」ごとに並べ替える（ADR-172）。組の中身・数は変えない。
     * 正規表現の繰り返し（`(?:…)+`）で連なりを取ると、定義が数百あるファイル（KOI-T-0007 など）で Java の正規表現が StackOverflowError になる
     * （毎時 PBT の XD-06・XD-18 が落ちた）ので、行を順に見る。
     */
    private fun sortMetaDefinitions(src: String): String {
        // ⭐️ 行ごとに処理する（正規表現の繰り返しで連なりを取らない: 大きいファイルで StackOverflowError になる）
        if (!src.contains(META_DEFINITION_PREFIX)) return src
        val lines = src.split('\n')
        // 最後の要素は最後の改行より後ろ（改行で終わっていれば空）。クラスの行は改行で終わっているものだけを組にする
        val terminated = lines.size - 1
        val out = StringBuilder()
        var i = 0
        while (i < lines.size) {
            if (isMetaDefinition(lines[i]) && i + 1 < terminated) {
                val blocks = mutableListOf<String>()
                while (i + 1 < terminated && isMetaDefinition(lines[i])) {
                    blocks += lines[i] + "\n" + lines[i + 1]
                    i += 2
                }
                blocks.sorted().forEach { out.append(it).append('\n') }
            } else {
                out.append(lines[i])
                if (i < lines.size - 1) out.append('\n')
                i++
            }
        }
        return out.toString()
    }

    private fun isMetaDefinition(line: String): Boolean = line.startsWith(META_DEFINITION_PREFIX) && line.endsWith(")")

    private fun sortedList(m: MatchResult): String {
        val items =
            m.groupValues[2]
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .sorted()
        return m.groupValues[1] + items.joinToString(",") + m.groupValues[3]
    }

    /**
     * Processor が例外を出したときの Logger の文言には stack trace が付く（KSP2 は「Error preparing X: <stack>」）。Processor 自身（と依存ライブラリ）の
     * frame は同じ道筋を通れば同じになるが、その先（Processor を呼ぶ KSP2・Bridge・エンジン・テスト基盤・JDK）は実行系ごとに必ず違う。
     * 最初に基盤側の frame が出たところから、その連なりの終わりまでを消す。Processor 側の frame の違いは消えない（ADR-023 の許容リスト）。
     */
    public val stackFrames: NormalizationRule =
        rule("stackFrames") { out ->
            out.copy(diagnostics = out.diagnostics.map { d -> d.copy(message = dropInfrastructureFrames(d.message)) })
        }

    private fun dropInfrastructureFrames(message: String): String {
        if ('(' !in message) return message
        var dropping = false
        val kept =
            message.lines().filter { line ->
                val frame = FRAME.matchEntire(line)
                when {
                    frame != null && dropping -> false
                    frame != null -> {
                        val owner = frame.groupValues[1].substringAfter('/')
                        if (INFRASTRUCTURE_PREFIXES.any { owner.startsWith(it) }) dropping = true
                        !dropping
                    }
                    dropping && MORE_FRAMES.matches(line) -> false
                    else -> {
                        dropping = false
                        true
                    }
                }
            }
        return kept.joinToString("\n")
    }

    /** `<ROOT>/a/b/Foo.kt:12:5` や `file:///…/Foo.kt:12` を `a/b/Foo.kt:12` にする。メッセージ先頭の位置も [DiagnosticRecord.location] に移す。 */
    public val diagnosticLocations: NormalizationRule =
        rule("diagnosticLocations") { out ->
            out.copy(
                diagnostics =
                    out.diagnostics.map { d ->
                        val fromLocation = d.location?.let(::parseLocation)
                        val head = LEADING_LOCATION.find(d.message)
                        when {
                            fromLocation != null -> d.copy(location = fromLocation)
                            head != null -> {
                                val loc = parseLocation(head.groupValues[1])
                                if (loc ==
                                    null
                                ) {
                                    d
                                } else {
                                    d.copy(location = loc, message = d.message.substring(head.range.last + 1).trimStart())
                                }
                            }
                            else -> d
                        }
                    },
            )
        }

    public val sort: NormalizationRule =
        rule("sort") { out ->
            out.copy(
                files = out.files.toSortedMap(),
                diagnostics =
                    out.diagnostics.sortedWith(
                        compareBy({ it.location ?: "" }, { it.severity }, { it.fromProcessor }, { it.message }),
                    ),
                rounds = out.rounds?.map { it.copy(generatedFiles = it.generatedFiles.sorted()) },
            )
        }

    // 位置の書き方: 「パス:行[:列]」。パスは .kt / .java で終わるもの
    private val LOCATION = Regex("""^(?:file://)?(.+?\.(?:kt|java|kts)):(\d+)(?::\d+)?$""")

    // stack trace の 1 行: `at pkg.Class.method(File.kt:12)`（`at` と `module/` は付くことも付かないこともある）
    private val FRAME = Regex("""^\s*(?:at\s+)?(\S+)\.[^\s.(]+\((?:[\w$.-]+(?::\d+)?|Native Method|Unknown Source)\)\s*$""")
    private val MORE_FRAMES = Regex("""^\s*\.\.\. \d+ (?:more|common frames omitted)\s*$""")

    // 実行系ごとに違う側（KSP2・Bridge・エンジン・テスト基盤・JDK）。Processor と依存ライブラリのパッケージは含めない
    private val INFRASTRUCTURE_PREFIXES =
        listOf(
            "com.google.devtools.ksp.",
            "ksp.com.google.devtools.ksp.",
            "me.tbsten.analysis.code.gen.",
            "io.kotest.",
            "kotlinx.coroutines.",
            "kotlin.coroutines.",
            "java.",
            "javax.",
            "jdk.",
            "sun.",
            "org.gradle.",
            "worker.org.gradle.",
        )
    private val B_SOURCE = Regex("""^project/src/[^/]+/(?:kotlin|java)/(.+)$""")
    private val B_STAGING = Regex("""^project/build/analysisCodeGen/staging/[^/]+/(.+)$""")
    private val LEADING_LOCATION = Regex("""^((?:file://)?\S+?\.(?:kt|java|kts):\d+(?::\d+)?):""")

    internal fun parseLocation(raw: String): String? {
        val m = LOCATION.find(raw.trim()) ?: return null
        var path = m.groupValues[1].replace('\\', '/')
        if (path.startsWith("$ROOT/")) {
            // 作業ディレクトリの中の置き場所の違いは本質的でない。K（kct）は入力を <ROOT>/sources/ に、生成物を
            // <ROOT>/ksp/sources/{kotlin,java,resources}/ に置くので、最初の sources/ より後ろ（= ソースルートか生成物のキー）にする。
            // B / N のランナーは同じ形の位置を返す決まり（ADR-023）
            path = path.removePrefix("$ROOT/")
            path =
                when {
                    // B / N（AnalysisCodegenTestRunner）は入力を `project/src/<SourceSet>/{kotlin,java}/` に、生成物を
                    // `project/build/analysisCodeGen/staging/<単位>/` に置く。K の `sources/` と `ksp/sources/` 以下と同じ形にそろえる
                    B_SOURCE.containsMatchIn(path) -> B_SOURCE.find(path)!!.groupValues[1]
                    B_STAGING.containsMatchIn(path) -> B_STAGING.find(path)!!.groupValues[1]
                    "sources/" in path -> path.substringAfter("sources/")
                    else -> path
                }
        }
        return "$path:${m.groupValues[2]}"
    }

    private fun normalizeText(text: String): String {
        if (text.isEmpty()) return text
        val lines =
            text
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .map { it.trimEnd(' ', '\t') }
        val body = lines.dropLastWhile { it.isEmpty() }
        return if (body.isEmpty()) "" else body.joinToString("\n", postfix = "\n")
    }

    private fun rule(
        name: String,
        block: (RunOutput) -> RunOutput,
    ): NormalizationRule =
        object : NormalizationRule {
            override val name = name

            override fun apply(output: RunOutput) = block(output)

            override fun toString() = "NormalizationRule($name)"
        }
}
