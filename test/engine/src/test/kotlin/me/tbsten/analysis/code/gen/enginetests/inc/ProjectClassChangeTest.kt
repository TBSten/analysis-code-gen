@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.inc

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import me.tbsten.analysis.code.gen.incremental.ProjectClassChange
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import java.io.File
import java.nio.file.Files
import javax.tools.ToolProvider

// INC-16 の補助（ADR-171）: プロジェクト内の依存のファサード（トップレベル関数・プロパティ）が変わったとき、クラス名ではなくメンバーの名前で追う。
// Kotlin のコンパイラは使わず、`kotlin.Metadata`（k = 2）を付けた Java のクラスでファサードの形を作る

/** [sources]（パス → Java のソース）をコンパイルしたクラスのディレクトリ。 */
private fun compileJava(sources: Map<String, String>): File {
    val root = Files.createTempDirectory("acg-facade").toFile()
    val src = File(root, "src").apply { mkdirs() }
    val out = File(root, "out").apply { mkdirs() }
    val files =
        sources.map { (path, text) ->
            File(src, path).apply {
                parentFile.mkdirs()
                writeText(text)
            }
        }
    val compiler = ToolProvider.getSystemJavaCompiler() ?: error("JDK の javac が無い")
    val status =
        compiler.run(
            null,
            null,
            null,
            "-d",
            out.path,
            "-classpath",
            System.getProperty("java.class.path"),
            *files
                .map {
                    it.path
                }.toTypedArray(),
        )
    check(status == 0) { "javac が失敗した" }
    return out
}

private fun facade(
    members: List<String>,
    names: List<String>,
    d1: String = "x",
    cls: String = "LibKt",
    meta: Boolean = true,
): String {
    val annotation =
        if (meta) {
            "@kotlin.Metadata(mv = {2, 4, 0}, k = 2, d1 = {\"$d1\"}, d2 = {${names.joinToString(", ") { "\"$it\"" }}})"
        } else {
            ""
        }
    return "package com.lib;\n$annotation\npublic final class $cls {\n${members.joinToString("\n") { "    $it" }}\n}\n"
}

private fun hashes(vararg sources: Pair<String, String>): Pair<Map<String, String>, Map<String, File>> {
    val dir = compileJava(sources.toMap())
    val entries = mapOf("lib" to dir)
    return ProjectClassChange.classHashes(entries) to entries
}

class ProjectClassChangeTest : IntegrationSpec({
    "ファサードにトップレベル関数を足すと、その関数の名前だけが影響を受ける" {
        val (before, _) = hashes("com/lib/LibKt.java" to facade(listOf("public static int foo() { return 1; }"), listOf("foo")))
        val (after, entries) =
            hashes(
                "com/lib/LibKt.java" to
                    facade(
                        listOf("public static int foo() { return 1; }", "public static int perfLibChanged() { return 1; }"),
                        listOf("foo", "perfLibChanged"),
                    ),
            )
        val names = ProjectClassChange.affectedNames(before, after, entries).shouldNotBeNull()
        names shouldContain "perfLibChanged"
        names shouldNotContain "foo"
        // ソースが書いた名前での絞り込み: 追加された関数を呼ぶファイルだけが dirty になる
        ProjectClassChange.mentions("fun use() = perfLibChanged()", names).shouldBeTrue()
        ProjectClassChange.mentions("fun other() = foo()", names).shouldBeFalse()
    }

    "ファサードがなくなると、そのメンバーの名前が影響を受ける" {
        val (before, _) = hashes("com/lib/LibKt.java" to facade(listOf("public static int foo() { return 1; }"), listOf("foo")))
        val (after, entries) = hashes("com/lib/Other.java" to "package com.lib;\npublic class Other {}\n")
        val names = ProjectClassChange.affectedNames(before, after, entries).shouldNotBeNull()
        names shouldContain "foo"
    }

    "メンバーの本体だけが変わっても、メンバーの名前は影響を受けない（宣言の形が同じため）" {
        val (before, _) = hashes("com/lib/LibKt.java" to facade(listOf("public static int foo() { return 1; }"), listOf("foo")))
        val (after, entries) = hashes("com/lib/LibKt.java" to facade(listOf("public static int foo() { return 2; }"), listOf("foo")))
        val names = ProjectClassChange.affectedNames(before, after, entries).shouldNotBeNull()
        names shouldNotContain "foo"
    }

    "プロパティのアクセサが変わると、プロパティの名前が影響を受ける" {
        val (before, _) = hashes("com/lib/LibKt.java" to facade(emptyList(), emptyList()))
        val (after, entries) = hashes("com/lib/LibKt.java" to facade(listOf("public static int getCount() { return 1; }"), listOf("count")))
        val names = ProjectClassChange.affectedNames(before, after, entries).shouldNotBeNull()
        names shouldContain "getCount"
        names shouldContain "count"
    }

    "メンバーも名前も変わらず宣言の ProtoBuf だけが変わったときは、追えないので null" {
        val (before, _) = hashes("com/lib/LibKt.java" to facade(listOf("public static int foo() { return 1; }"), listOf("foo"), d1 = "a"))
        val (after, entries) =
            hashes(
                "com/lib/LibKt.java" to facade(listOf("public static int foo() { return 1; }"), listOf("foo"), d1 = "b"),
            )
        ProjectClassChange.affectedNames(before, after, entries).shouldBeNull()
    }

    "Kotlin のメタデータが無い XxxKt は、今までどおり追えないので null" {
        val (before, _) = hashes("com/lib/LibKt.java" to facade(listOf("public static int foo() { return 1; }"), emptyList(), meta = false))
        val (after, entries) =
            hashes(
                "com/lib/LibKt.java" to facade(listOf("public static int bar() { return 1; }"), emptyList(), meta = false),
            )
        ProjectClassChange.affectedNames(before, after, entries).shouldBeNull()
    }

    "ファサードでないクラスの変更は、今までどおりクラスの単純名で追う" {
        val (before, _) = hashes("com/lib/Base.java" to "package com.lib;\npublic class Base { public int id; }\n")
        val (after, entries) = hashes("com/lib/Base.java" to "package com.lib;\npublic class Base { public long id; }\n")
        ProjectClassChange.affectedNames(before, after, entries).shouldNotBeNull() shouldContain "Base"
    }
})
