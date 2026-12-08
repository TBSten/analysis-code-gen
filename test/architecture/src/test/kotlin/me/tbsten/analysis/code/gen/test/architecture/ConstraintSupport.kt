@file:OptIn(ExperimentalKatachiApi::class)

package me.tbsten.analysis.code.gen.test.architecture

import java.io.File
import me.tbsten.katachi.ExperimentalKatachiApi
import me.tbsten.katachi.dsl.FileConstraintFailure
import me.tbsten.katachi.dsl.FileConstraintFix
import me.tbsten.katachi.dsl.FileConstraintReason
import me.tbsten.katachi.dsl.FileConstraintScope

// import の許可リストで守りたいのは「どのモジュールに依存しないか」（AA・エンジン・KSP・Gradle）で、JDK と Kotlin 標準ライブラリは
// どのモジュールも使う。パッケージを 1 つずつ並べると実装が JDK の別の部分を使うたびに定義を直すことになるので、一括で許す（ADR-119）
/** JDK（java.io・java.nio・java.util.zip など） */
const val JDK = "java.**"

/** Kotlin 標準ライブラリ */
const val KOTLIN_STDLIB = "kotlin.**"

/** project-model の JSON など、モジュールの境界には関わらない直列化ライブラリ */
const val KOTLINX_SERIALIZATION = "kotlinx.serialization.**"

/** Kotlin コンパイラと AA（org.jetbrains.kotlin.analysis.api）。AA に依存してよいモジュールだけが import する */
const val KOTLIN_COMPILER = "org.jetbrains.kotlin.**"

/** ケース ID 付きテストの基底クラス（ADR-030）。種別ごとに 1 つ */
const val CASE_SPECS = "{UnitSpec,IntegrationSpec,E2ESpec,DiffSpec,PbtSpec,BenchSpec}"

/** AA が前提とする IntelliJ Platform */
const val INTELLIJ = "com.intellij.**"

/**
 * 上流から写したファイルは、上流のヘッダの直後に出所の 3 行（先頭は [PORTED_FROM_MARKER]）を持つ（ADR-018、`.claude/rules/porting.md`）。
 * 中身の正しさ（SHA・port-map.csv との一致）は scripts/lic01/check_provenance.py が見る。ここでは Role に置いた時点で出所があることを守る。
 * 上流の testData はヘッダの後ろに複数ファイルの区切りが続くので、行の位置は決めずにファイル全体から探す
 */
fun FileConstraintScope.portedFromHeader() = fileConstraint("上流から写したファイルは出所の 3 行を書く") { subject ->
    subject.files.mapNotNull { file ->
        val hasHeader = File(subject.projectRoot, file).useLines { lines -> lines.any { it.startsWith(PORTED_FROM_MARKER) } }
        if (hasHeader) return@mapNotNull null
        FileConstraintFailure(
            file = file,
            reasons = listOf(FileConstraintReason("Missing", "$PORTED_FROM_MARKER<owner>/<repo>@<40 桁 SHA>:<上流パス>")),
            howToFix = listOf(FileConstraintFix("skill port-from-ksp2 の手順で、上流のヘッダの直後に出所の 3 行を足す")),
        )
    }
}

// 出所の行の先頭。check_provenance.py（LIC-01）はこの文字列をそのまま含む行を出所の行として書式を検査するため、
// このファイル自身が誤検知されないよう分けて組み立てる
private val PORTED_FROM_MARKER = listOf("// Ported", "From: ").joinToString("-")

/**
 * 各モジュールの build.gradle.kts は convention plugin（`id("acg.*")`）を使い、共通設定を個別に書かない（`.claude/rules/kotlin-code.md`）。
 * 例外: ルート（Dokka の集約だけ）、:quality（検査タスクだけの java モジュール）、:architecture-test（katachi scaffold が書いたもの）
 */
fun FileConstraintScope.conventionPluginRequired() = fileConstraint("モジュールの build.gradle.kts は convention plugin を使う") { subject ->
    subject.files
        .filterNot { it in CONVENTION_PLUGIN_EXEMPT }
        .mapNotNull { file ->
            val text = File(subject.projectRoot, file).readText()
            if (CONVENTION_PLUGIN.containsMatchIn(text)) return@mapNotNull null
            FileConstraintFailure(
                file = file,
                reasons = listOf(FileConstraintReason("Missing", "plugins { id(\"acg.<name>\") }")),
                howToFix = listOf(FileConstraintFix("build-logic の acg.jvm / acg.library / acg.gradle-plugin / acg.tests のどれかを plugins { } に足す")),
            )
        }
}

private val CONVENTION_PLUGIN = Regex("""id\("acg\.[a-z-]+"\)""")

private val CONVENTION_PLUGIN_EXEMPT = setOf("build.gradle.kts", "test/quality/build.gradle.kts", "test/architecture/build.gradle.kts")
