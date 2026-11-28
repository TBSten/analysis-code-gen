package me.tbsten.analysis.code.gen.testfoundation

/**
 * そのOSの実機でしか確かめられないケースに付ける印（ADR-089）。`case(..., os = CaseOs.Mac)` の形で書く。
 *
 * - kotest Tag に [tag]（`os-mac` / `os-windows`）が付く。OS 別の job は `-Pacg.kotest.tags=os-windows` のように絞って流せる
 * - 実行中の OS と違うときは skip される（Linux の CI では流れない）。`-Pacg.osCases=all` なら OS に関係なく流す（手元の確認用）
 * - 保留（[PendingCase]）を外して「有効」と数えてよいのは、その OS の job が PR または定期実行で動いているときだけ。
 *   job が無いと `:quality:checkCaseIds` が落とす（[me.tbsten.analysis.code.gen.testfoundation.check.OsJobs]）
 */
enum class CaseOs(val tag: String, val label: String, private val runnerKeyword: String, private val osNameKeyword: String) {
    Mac("os-mac", "macOS", "macos", "mac"),
    Windows("os-windows", "Windows", "windows", "windows"),
    ;

    /** [osName]（`os.name`）がこの OS か。 */
    fun matches(osName: String): Boolean = osName.lowercase().contains(osNameKeyword)

    /** GitHub Actions の `runs-on` の値がこの OS のランナーか。 */
    fun isRunner(runsOn: String): Boolean = runsOn.lowercase().contains(runnerKeyword)

    companion object {
        fun parse(text: String): CaseOs? = entries.firstOrNull { it.name.equals(text, ignoreCase = true) }
    }
}
