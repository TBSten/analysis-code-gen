package me.tbsten.analysis.code.gen.gradle

/**
 * 利用者の Kotlin（KGP）の版が、対応する版の一覧（`gradle/kotlin-versions.txt`、ADR-011）にあるかを調べる（VER-01）。
 *
 * | 利用者の Kotlin | 結果 |
 * |---|---|
 * | 一覧にある | 対応 |
 * | 最低対応版（baseline）より古い | 止める |
 * | 一覧に無いプレリリース | 止める（一覧から外れたプレリリース。VER-06） |
 * | 最新の stable と同じメジャーで、一覧に無い stable | 警告（ベストエフォート） |
 * | 最新より新しいメジャー | 止める |
 */
internal class AnalysisCodegenKotlinVersionSupport(
    private val supported: List<Entry>,
) {
    internal data class Entry(val version: String, val role: String)

    internal sealed interface Verdict {
        data object Supported : Verdict

        data class BestEffort(val message: String) : Verdict

        data class Unsupported(val message: String) : Verdict
    }

    fun check(used: String): Verdict {
        if (supported.any { it.version == used }) return Verdict.Supported
        val usedKey = VersionKey.parse(used) ?: return Verdict.Unsupported(explain(used, "版の形式が読めない"))
        val baseline = supported.firstOrNull { it.role == "baseline" }?.let { VersionKey.parse(it.version) }
        val latest = supported.mapNotNull { VersionKey.parse(it.version) }.maxOrNull()
        return when {
            baseline != null && usedKey < baseline -> Verdict.Unsupported(explain(used, "最低対応版 ${baseline.text} より古い"))
            usedKey.isPrerelease -> Verdict.Unsupported(explain(used, "対応するプレリリースではない"))
            latest != null && usedKey.major > latest.major -> Verdict.Unsupported(explain(used, "対応する最新 ${latest.text} より新しいメジャー"))
            else -> Verdict.BestEffort(explain(used, "動作を確認した版ではない。最も近い版で動かす（ベストエフォート）"))
        }
    }

    private fun explain(
        used: String,
        reason: String,
    ): String =
        "analysisCodeGen: Kotlin $used は対応表に無い（$reason）。" +
            "対応している Kotlin: ${supported.joinToString(", ") { it.version }}。" +
            "対応表は docs の Install ページを参照"

    /** `2.4.0`、`2.5.0-RC2`、`2.5.0-dev-1234`。stable > RC > Beta > dev の順（scripts/kotlin-versions.py と同じ）。 */
    private data class VersionKey(
        val text: String,
        val major: Int,
        val minor: Int,
        val patch: Int,
        val maturity: Int,
        val number: Int,
        val build: Int,
    ) : Comparable<VersionKey> {
        val isPrerelease: Boolean get() = maturity != STABLE

        override fun compareTo(other: VersionKey): Int =
            compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.maturity }, { it.number }, { it.build })

        companion object {
            private const val STABLE = 3
            private val PATTERN = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-(dev|Beta|RC)(\d*)(?:-(\d+))?)?$""")

            fun parse(text: String): VersionKey? {
                val m = PATTERN.matchEntire(text) ?: return null
                val (major, minor, patch, kind, n, build) = m.destructured
                val maturity =
                    when (kind) {
                        "dev" -> 0
                        "Beta" -> 1
                        "RC" -> 2
                        else -> STABLE
                    }
                return VersionKey(
                    text,
                    major.toInt(),
                    minor.toInt(),
                    patch.toInt(),
                    maturity,
                    n.toIntOrNull() ?: 0,
                    build.toIntOrNull() ?: 0,
                )
            }
        }
    }

    companion object {
        /** build-info の `kotlinVersions`（`<版>:<役割>` のカンマ区切り）から作る。 */
        fun parse(encoded: String): AnalysisCodegenKotlinVersionSupport =
            AnalysisCodegenKotlinVersionSupport(
                encoded
                    .split(',')
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .map { it.substringBefore(':') to it.substringAfter(':') }
                    .map { (version, role) -> Entry(version, role) },
            )
    }
}
