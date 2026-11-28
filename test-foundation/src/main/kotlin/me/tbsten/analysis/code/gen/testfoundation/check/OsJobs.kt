package me.tbsten.analysis.code.gen.testfoundation.check

import me.tbsten.analysis.code.gen.testfoundation.CaseOs
import java.nio.file.Files
import java.nio.file.Path

/**
 * OS 別のケース（[CaseOs]）を実際に流す job が、GitHub Actions の workflow にあるかを調べる（ADR-089）。
 *
 * 数えてよいのは、次を全部満たす job だけ（YAML は読まず、行の形で判断する。workflow は `on:` と `jobs:` の 2 段の素直な書き方を保つ）:
 * - workflow の `on:` に `pull_request`（PR ごと）か `schedule`（定期実行）がある
 * - job の `runs-on`（matrix の `os:` を含む）がその OS のランナー
 * - job が `gradlew` を実行する（テストを流す）
 * - job に `if: false` が付いていない
 */
object OsJobs {
    /** 各 OS を流す job の名前（`<workflow ファイル>:<job>`）。無い OS はキーが無い。 */
    fun detect(workflowsDir: Path): Map<CaseOs, List<String>> {
        if (!Files.isDirectory(workflowsDir)) return emptyMap()
        val found = mutableMapOf<CaseOs, MutableList<String>>()
        Files.list(workflowsDir).use { files ->
            files
                .filter { it.fileName.toString().let { n -> n.endsWith(".yml") || n.endsWith(".yaml") } }
                .sorted()
                .forEach { file ->
                    val text = Files.readString(file)
                    for ((job, body) in jobsOf(text)) {
                        for (os in detect(text, body)) found.getOrPut(os) { mutableListOf() } += "${file.fileName}:$job"
                    }
                }
        }
        return found
    }

    internal fun detect(
        workflow: String,
        jobBody: String,
    ): List<CaseOs> {
        if (!hasTrigger(workflow)) return emptyList()
        if (!jobBody.contains("gradlew")) return emptyList()
        if (Regex("""(?m)^\s{4}if:\s*false\s*$""").containsMatchIn(jobBody)) return emptyList()
        val runners =
            jobBody.lines().filter { l ->
                val t = l.trim().removePrefix("- ")
                t.startsWith("runs-on:") || Regex("""\bos:""").containsMatchIn(t)
            }
        return CaseOs.entries.filter { os -> runners.any { os.isRunner(it) } }
    }

    private fun hasTrigger(workflow: String): Boolean {
        val lines = workflow.lines()
        val start = lines.indexOfFirst { it.trimEnd() == "on:" || it.startsWith("on:") }
        if (start < 0) return false
        val body = lines.drop(start + 1).takeWhile { it.isBlank() || it.startsWith(" ") || it.startsWith("#") }
        return body.any { l -> Regex("""^\s{2}(pull_request|schedule):""").containsMatchIn(l) } ||
            lines[start].let { Regex("""\b(pull_request|schedule)\b""").containsMatchIn(it) }
    }

    /** `jobs:` の直下（2 字下げ）の job 名と、その本体の文字列。 */
    internal fun jobsOf(workflow: String): List<Pair<String, String>> {
        val lines = workflow.lines()
        val start = lines.indexOfFirst { it.trimEnd() == "jobs:" }
        if (start < 0) return emptyList()
        val result = mutableListOf<Pair<String, String>>()
        var name: String? = null
        val body = StringBuilder()
        for (line in lines.drop(start + 1)) {
            if (line.isNotBlank() && !line.startsWith(" ") && !line.startsWith("#")) break
            val header = Regex("""^ {2}([A-Za-z0-9_-]+):\s*$""").find(line)
            if (header != null) {
                name?.let { result += it to body.toString() }
                name = header.groupValues[1]
                body.clear()
            } else {
                body.appendLine(line)
            }
        }
        name?.let { result += it to body.toString() }
        return result
    }
}
