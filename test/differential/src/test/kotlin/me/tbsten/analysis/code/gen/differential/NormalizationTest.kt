package me.tbsten.analysis.code.gen.differential

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.bind
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import me.tbsten.analysis.code.gen.pbt.run.acgCheckAll
import me.tbsten.analysis.code.gen.testfoundation.UnitSpec

private val normalizer = Normalizer.default()

private fun output(
    files: Map<String, String>,
    diagnostics: List<DiagnosticRecord> = emptyList(),
    roots: List<String> = emptyList(),
    success: Boolean = true,
    rounds: List<RoundRecord>? = null,
) = RunOutput(success, files, diagnostics, rounds, roots)

private fun same(
    a: RunOutput,
    b: RunOutput,
): Boolean {
    val na = normalizer.normalize(a)
    val nb = normalizer.normalize(b)
    return na == nb && OutputComparator.compare(na, nb, Aspect.entries.toSet()).isEmpty()
}

// 行の中身に使う文字（空白と改行は別に混ぜる。行頭のインデントは空白で表す）
private val lineChars = ('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('(', ')', '{', '}', '.', ':', '"', '=', ' ')
private val lineArb = Arb.list(Arb.element(lineChars), 0..30).map { it.joinToString("") }
private val linesArb = Arb.list(lineArb, 1..12)

class NormalizationTest : UnitSpec({
    case("XD-16", "正規化の規則（パス・順序・改行・埋め込み値・Logger の位置）が、本質的な差を消さずに非本質的な差だけを消す") {
        // ---- 消す: 非本質的な差 ----

        // 改行コード・行末の空白・末尾の空行
        // 固定 seed・回帰の再生は PBT 基盤（ADR-022）に任せる
        acgCheckAll("XD-16 改行と行末の空白の違いは消える", linesArb, prIterations = 200) { lines ->
            val lf = lines.joinToString("\n", postfix = "\n")
            val crlf = lines.joinToString("\r\n") { "$it  " } + "\r\n\r\n"
            same(output(mapOf("kotlin/A.kt" to lf)), output(mapOf("kotlin/A.kt" to crlf))) shouldBe true
        }

        // 実行ごとの絶対パス（作業ディレクトリ）と区切り文字
        same(
            output(
                mapOf("kotlin/A.kt" to "// from /tmp/run-1/sources/A.kt\n"),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "w", "/tmp/run-1/sources/com/a/A.kt:3:9")),
                roots = listOf("/tmp/run-1"),
            ),
            output(
                mapOf("kotlin\\A.kt" to "// from C:\\work\\run-2/sources/A.kt\n"),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "w", "file://C:/work/run-2/sources/com/a/A.kt:3")),
                roots = listOf("C:\\work\\run-2"),
            ),
        ) shouldBe true

        // ファイルの列挙順・診断の並び・ラウンド内の並び
        val files = (1..8).associate { "kotlin/F$it.kt" to "class F$it\n" }
        val diags = (1..4).map { DiagnosticRecord(DiagnosticRecord.Severity.Warning, "m$it", "A.kt:$it") }
        same(
            output(files, diags, rounds = listOf(RoundRecord(1, files.keys.toList()))),
            output(
                files.entries.reversed().associate { it.toPair() },
                diags.reversed(),
                rounds = listOf(RoundRecord(1, files.keys.reversed())),
            ),
        ) shouldBe true

        // 生成日時の埋め込み
        same(
            output(
                mapOf(
                    "java/A.java" to "@javax.annotation.processing.Generated(value = \"x\", date = \"2026-11-26T01:02:03Z\")\nclass A {}\n",
                ),
            ),
            output(
                mapOf(
                    "java/A.java" to "@javax.annotation.processing.Generated(value = \"x\", date = \"2027-01-01T00:00:00Z\")\nclass A {}\n",
                ),
            ),
        ) shouldBe true

        // Logger の位置: 文言の先頭の「パス:行:」と location の書き方の違い、列
        same(
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "/r/sources/com/a/A.kt:7:3: bad", null, true)),
                listOf("/r"),
            ),
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "bad", "com/a/A.kt:7", true))),
        ) shouldBe true

        // K（kct）の `<作業>/sources/…` と B・N の `<作業>/project/src/<SourceSet>/kotlin/…`、生成物の `ksp/sources/kotlin/…` と
        // `project/build/analysisCodeGen/staging/<単位>/kotlin/…` は、置き場所の違いなので同じ位置にそろえる
        same(
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "bad", "/runk/sources/com/a/A.kt:7", true)),
                listOf("/runk"),
            ),
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "bad", "/runb/project/src/main/kotlin/com/a/A.kt:7", true)),
                listOf("/runb"),
            ),
        ) shouldBe true
        same(
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "w", "/runk/ksp/sources/kotlin/G.kt:2", true)),
                listOf("/runk"),
            ),
            output(
                emptyMap(),
                listOf(
                    DiagnosticRecord(
                        DiagnosticRecord.Severity.Warning,
                        "w",
                        "/runb/project/build/analysisCodeGen/staging/main/kotlin/G.kt:2",
                        true,
                    ),
                ),
                listOf("/runb"),
            ),
        ) shouldBe true

        // Logger の文言に出る Object の識別ハッシュ（実行のたびに変わる）
        same(
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "skip definition -> Foo\$Bar@efcc45c3 -> module", null, true)),
            ),
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "skip definition -> Foo\$Bar@1b2d9a07 -> module", null, true)),
            ),
        ) shouldBe true

        // kotlin-inject の dumpGraph が出す、10 進の識別ハッシュ（`hashCode()` をそのまま書く。ADR-162）
        same(
            output(
                emptyMap(),
                listOf(
                    DiagnosticRecord(DiagnosticRecord.Severity.Warning, "└Constructor@2004588756: com.example.OrderRepository", null, true),
                ),
            ),
            output(
                emptyMap(),
                listOf(
                    DiagnosticRecord(DiagnosticRecord.Severity.Warning, "└Constructor@1031193433: com.example.OrderRepository", null, true),
                ),
            ),
        ) shouldBe true

        // Logger の文言に出る所要時間（「in 2.96s」）
        same(
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "Koin Configuration Generated in 4.165842924s", null, true)),
            ),
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "Koin Configuration Generated in 573.930684ms", null, true)),
            ),
        ) shouldBe true

        // Processor の例外の stack trace: Processor 側の frame は同じなので残り、KSP2・Bridge・テスト基盤の frame（実行系ごとに違う）は消える
        val processorFrames = "Error preparing X: boom\ncom.squareup.Foo.run(Foo.kt:84)\ncom.squareup.Bar.process(Bar.kt:92)\n"
        same(
            output(
                emptyMap(),
                listOf(
                    DiagnosticRecord(
                        DiagnosticRecord.Severity.Error,
                        processorFrames + "me.tbsten.analysis.code.gen.differential.ProcessorRecorder.process(ProcessorRecorder.kt:73)\n" +
                            "com.google.devtools.ksp.impl.KotlinSymbolProcessing.execute(KotlinSymbolProcessing.kt:636)\n" +
                            "java.base/java.lang.reflect.Method.invoke(Method.java:580)",
                        null,
                        true,
                    ),
                ),
            ),
            output(
                emptyMap(),
                listOf(
                    DiagnosticRecord(
                        DiagnosticRecord.Severity.Error,
                        processorFrames + "me.tbsten.analysis.code.gen.differential.ProcessorRecorder.process(ProcessorRecorder.kt:73)\n" +
                            "me.tbsten.analysis.code.gen.ksp.bridge.KspEngineProcessor.process(KspEngineProcessor.kt:122)\n" +
                            "\tat me.tbsten.analysis.code.gen.engine.UnitRun.run(UnitRun.kt:87)\n... 12 more",
                        null,
                        true,
                    ),
                ),
            ),
        ) shouldBe true

        // ---- 残す: 本質的な差 ----

        // 10 進の識別ハッシュの規則は、名前の違い・桁の少ない数字・メールアドレスのような @ は消さない
        same(
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "└Constructor@2004588756: A", null, true))),
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "└Provides@2004588756: A", null, true))),
        ) shouldBe false
        same(
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "at Foo@12 in A", null, true))),
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "at Foo@13 in A", null, true))),
        ) shouldBe false
        same(
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "mail to 1@example.com", null, true))),
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "mail to 2@example.com", null, true))),
        ) shouldBe false

        // 識別ハッシュ以外の違い（名前・ハッシュに見えない @ の後ろ）は残る
        same(
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "skip -> Foo@efcc45c3", null, true))),
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "skip -> Bar@efcc45c3", null, true))),
        ) shouldBe false
        same(
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "annotated @Inject here", null, true))),
            output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Logging, "annotated @Named here", null, true))),
        ) shouldBe false

        // 所要時間に見えない数字（件数など）は残る
        same(
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "found 1650 definitions in 4 modules", null, true)),
            ),
            output(
                emptyMap(),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Warning, "found 1650 definitions in 5 modules", null, true)),
            ),
        ) shouldBe false

        // Processor 自身の frame の違い（行番号・呼び出し元）と、例外の文言の違いは残る
        for (other in listOf(
            processorFrames.replace("Foo.kt:84", "Foo.kt:85"),
            processorFrames.replace("Bar.process", "Baz.process"),
            processorFrames.replace("boom", "bang"),
        )) {
            same(
                output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, processorFrames, null, true))),
                output(emptyMap(), listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, other, null, true))),
            ) shouldBe false
        }

        // 中身の 1 文字の違い（行頭のインデントを含む）
        acgCheckAll("XD-16 中身の 1 文字の違いは残る", Arb.bind(linesArb, Arb.int(0..1000)) { l, i -> l to i }, prIterations = 200) { (lines, seed) ->
            val text = lines.joinToString("\n", postfix = "\n")
            val positions = text.indices.filter { text[it] != '\n' }
            if (positions.isNotEmpty()) {
                val i = positions[seed % positions.size]
                val changed = text.substring(0, i) + (if (text[i] == 'x') 'y' else 'x') + text.substring(i + 1)
                same(output(mapOf("kotlin/A.kt" to text)), output(mapOf("kotlin/A.kt" to changed))) shouldBe false
            }
        }
        same(output(mapOf("kotlin/A.kt" to "fun a() {\n    b()\n}\n")), output(mapOf("kotlin/A.kt" to "fun a() {\n  b()\n}\n"))) shouldBe
            false
        // 空行の数（末尾以外）
        same(output(mapOf("kotlin/A.kt" to "a\n\nb\n")), output(mapOf("kotlin/A.kt" to "a\nb\n"))) shouldBe false
        // ファイルの有無・パス・出力の種類
        same(output(mapOf("kotlin/A.kt" to "a\n")), output(emptyMap())) shouldBe false
        same(output(mapOf("kotlin/A.kt" to "a\n")), output(mapOf("kotlin/B.kt" to "a\n"))) shouldBe false
        same(output(mapOf("kotlin/A.kt" to "a\n")), output(mapOf("resources/A.kt" to "a\n"))) shouldBe false
        // 空のファイルと改行 1 つだけのファイル（中身が無い同士は同じ扱い）は区別しないが、中身のあるファイルとは区別する
        same(output(mapOf("kotlin/A.kt" to "")), output(mapOf("kotlin/A.kt" to " \n"))) shouldBe true
        same(output(mapOf("kotlin/A.kt" to "")), output(mapOf("kotlin/A.kt" to "a"))) shouldBe false
        // 成否
        same(output(emptyMap(), success = true), output(emptyMap(), success = false)) shouldBe false
        // 診断の重さ・文言・行番号・ファイル・件数
        val base = DiagnosticRecord(DiagnosticRecord.Severity.Error, "bad", "com/a/A.kt:7", true)
        listOf(
            base.copy(severity = DiagnosticRecord.Severity.Warning),
            base.copy(message = "bad!"),
            base.copy(location = "com/a/A.kt:8"),
            base.copy(location = "com/b/A.kt:7"),
        ).forEach { other -> same(output(emptyMap(), listOf(base)), output(emptyMap(), listOf(other))) shouldBe false }
        same(output(emptyMap(), listOf(base)), output(emptyMap(), listOf(base, base))) shouldBe false
        // ラウンドの区切り（同じファイルでも出たラウンドが違えば違う）
        same(
            output(emptyMap(), rounds = listOf(RoundRecord(1, listOf("kotlin/A.kt", "kotlin/B.kt")))),
            output(emptyMap(), rounds = listOf(RoundRecord(1, listOf("kotlin/A.kt")), RoundRecord(2, listOf("kotlin/B.kt")))),
        ) shouldBe false
        // 埋め込み値の規則は日時だけを消し、他の属性の違いは残す
        same(
            output(mapOf("java/A.java" to "@Generated(value = \"a\", date = \"d1\")\n")),
            output(mapOf("java/A.java" to "@Generated(value = \"b\", date = \"d1\")\n")),
        ) shouldBe false
        // 絶対パスの置き換えは roots に挙げたものだけ（中身に書かれた別のパスは残す）
        same(
            output(mapOf("kotlin/A.kt" to "// /opt/a\n"), roots = listOf("/tmp/r")),
            output(mapOf("kotlin/A.kt" to "// /opt/b\n"), roots = listOf("/tmp/r")),
        ) shouldBe false
    }

    "B / N の Gradle 形式のソースルートは、K の sources/ と同じ位置になる（行は消さない）" {
        val k =
            normalizer.normalize(
                output(
                    emptyMap(),
                    listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "m", "/r/sources/com/a/A.kt:7", true)),
                    listOf("/r"),
                ),
            )
        val n =
            normalizer.normalize(
                output(
                    emptyMap(),
                    listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "m", "/r/project/src/main/kotlin/com/a/A.kt:7", true)),
                    listOf("/r"),
                ),
            )
        n shouldBe k
        val otherLine =
            normalizer.normalize(
                output(
                    emptyMap(),
                    listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "m", "/r/project/src/main/kotlin/com/a/A.kt:8", true)),
                    listOf("/r"),
                ),
            )
        otherLine shouldNotBe k
    }

    "規則は冪等（2 回当てても変わらない）" {
        val out =
            output(
                mapOf("kotlin\\B.kt" to "b  \r\n", "kotlin/A.kt" to "a"),
                listOf(DiagnosticRecord(DiagnosticRecord.Severity.Error, "/r/sources/A.kt:1:1: e", null, true)),
                listOf("/r"),
            )
        val once = normalizer.normalize(out)
        normalizer.normalize(once) shouldBe once
    }

    "比較器は観点ごとに不一致を返し、読みやすい差分を付ける" {
        val k = normalizer.normalize(output(mapOf("kotlin/A.kt" to "line1\nline2\nline3\n")))
        val b = normalizer.normalize(output(mapOf("kotlin/A.kt" to "line1\nLINE2\nline3\n")))
        val mismatches = OutputComparator.compare(k, b, setOf(Aspect.GeneratedSources))
        mismatches.single().aspect shouldBe Aspect.GeneratedSources
        mismatches
            .single()
            .detail
            .lines()
            .any { it.startsWith("> 2: line2") } shouldBe true
        OutputComparator.compare(k, b, setOf(Aspect.GeneratedResources)).shouldBeEmpty()
        OutputComparator.compare(k, b, setOf(Aspect.GeneratedSources, Aspect.BuildResult)).shouldNotBeEmpty()
        k shouldNotBe b
    }
    // ADR-099: ビルドが両方とも失敗したときは、失敗するまでに残った生成物の違い（KSP2 は残し、出力のトランザクションは残さない）を比べない
    "両方が失敗したビルドは生成物を比べず、成否と診断は比べる" {
        val k = normalizer.normalize(output(mapOf("kotlin/A.kt" to "partial"), success = false))
        val b = normalizer.normalize(output(emptyMap(), success = false))
        OutputComparator.compare(k, b, setOf(Aspect.GeneratedSources, Aspect.GeneratedResources)).shouldBeEmpty()
        // 片方だけが失敗したときは、成否の不一致と、生成物の不一致の両方が出る
        val bOk = normalizer.normalize(output(emptyMap(), success = true))
        OutputComparator
            .compare(k, bOk, setOf(Aspect.BuildResult, Aspect.GeneratedSources))
            .map { it.aspect }
            .toSet() shouldBe setOf(Aspect.BuildResult, Aspect.GeneratedSources)
    }
    // ADR-099: kct は KSP のエラーのあともコンパイルを続けるが、analysisCodeGen は生成に失敗した時点で止まる
    "Processor が失敗した両方失敗のビルドは、コンパイラの診断を比べず、Logger の出力は比べる" {
        val log = DiagnosticRecord(DiagnosticRecord.Severity.Error, "bad", fromProcessor = true)
        val kotlinc = DiagnosticRecord(DiagnosticRecord.Severity.Error, "One type argument expected", location = "source.kt:5")
        val k = normalizer.normalize(output(emptyMap(), listOf(kotlinc, log), success = false))
        val b = normalizer.normalize(output(emptyMap(), listOf(log), success = false))
        OutputComparator.compare(k, b, setOf(Aspect.Diagnostics)).shouldBeEmpty()
        // 例外は kct が診断に出さず、Bridge は Error の診断にする
        val crash = DiagnosticRecord(DiagnosticRecord.Severity.Error, "ラウンド 1 の process で例外が出た: java.lang.NullPointerException")
        val kCrash = normalizer.normalize(output(emptyMap(), emptyList(), success = false))
        val bCrash = normalizer.normalize(output(emptyMap(), listOf(crash), success = false))
        OutputComparator.compare(kCrash, bCrash, setOf(Aspect.Diagnostics)).shouldBeEmpty()
        // Processor が失敗していない両方失敗（kotlinc のエラー）は、診断を比べる
        val kPlain = normalizer.normalize(output(emptyMap(), listOf(kotlinc), success = false))
        val bPlain = normalizer.normalize(output(emptyMap(), emptyList(), success = false))
        OutputComparator.compare(kPlain, bPlain, setOf(Aspect.Diagnostics)).shouldNotBeEmpty()
        // Logger の出力は比べる
        val bNoLog = normalizer.normalize(output(emptyMap(), emptyList(), success = false))
        OutputComparator.compare(k, bNoLog, setOf(Aspect.Logs)).shouldNotBeEmpty()
    }
    // ADR-099: 集合として使われる @MetaApplication の configurations の並びは本質ではない
    "@MetaApplication の configurations の並びを揃え、中身は消さない" {
        fun meta(list: String) = output(mapOf("kotlin/KoinMeta.kt" to "@MetaApplication(x=1,configurations=[$list],y=2)\nfun a() {}\n"))
        same(meta("\"b\",\"a\""), meta("\"a\",\"b\"")) shouldBe true
        same(meta("\"a\",\"b\""), meta("\"a\",\"c\"")) shouldBe false
    }

    // ADR-172: KMP の SourceSet の並び（K は葉が先、B はパス順）で変わる @MetaDefinition の並びは本質ではない
    "@MetaDefinition の並びを揃え、定義の中身・数は消さない" {
        fun def(name: String) = "@MetaDefinition(\"com.example.$name\",moduleTagId=\"x:M\")\npublic class _KSP_ComExample$name\n"

        fun meta(vararg names: String) =
            output(
                mapOf(
                    "kotlin/jsMain/KoinMeta-1.kt" to
                        "import org.koin.meta.annotations.*\n@MetaModule(\"com.example.M\",id=\"x\")\npublic class _KSP_ComExampleM\n" +
                        names.joinToString("") { def(it) },
                ),
            )
        same(meta("Ios", "Home"), meta("Home", "Ios")) shouldBe true
        same(meta("Ios", "Home"), meta("Home", "Other")) shouldBe false
        same(meta("Ios", "Home"), meta("Ios")) shouldBe false
    }

    // 毎時 PBT の XD-06・XD-18 が KOI-T-0007（定義が多い KMP の Koin）で StackOverflowError になった（正規表現の繰り返しが深くなる）。数千の定義でも落ちない
    "@MetaDefinition が数千あっても並びを揃えられる（正規表現の再帰で落ちない）" {
        fun def(name: String) = "@MetaDefinition(\"com.example.$name\",moduleTagId=\"x:M\")\npublic class _KSP_ComExample$name\n"
        val names = (0 until 5000).map { "D$it" }

        fun meta(order: List<String>) =
            output(mapOf("kotlin/jsMain/KoinMeta-1.kt" to "import org.koin.meta.annotations.*\n" + order.joinToString("") { def(it) }))
        same(meta(names), meta(names.reversed())) shouldBe true
        same(meta(names), meta(names.dropLast(1))) shouldBe false
    }
})
