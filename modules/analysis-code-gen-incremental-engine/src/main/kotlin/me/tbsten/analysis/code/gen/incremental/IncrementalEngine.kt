@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.incremental

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File

/**
 * 増分処理 Level 2（ADR-015、ADR-075）。AA に依存しない。ファイルはすべて rootDir からの相対パス。
 */
@InternalAnalysisCodegenApi
@Serializable
public data class InputSnapshot(
    /** ソースの相対パス → 内容のハッシュ（Processing Scope のソースだけ）。 */
    val sources: Map<String, String>,
    /**
     * これが変わったら全件処理: ライブラリのクラスパス、コンパイラオプション、Processor の JAR、`Full` 宣言のオプション
     * （ADR-051、[OptionChangeJudge]）、Scope の外から見えるソース・上流の生成物、各バージョン。
     */
    val globalFingerprint: String,
    /** Processor が読んだと宣言したファイル（リソースなど）の相対パス → 内容のハッシュ。無ければ空文字。 */
    val externalInputs: Map<String, String>,
    /** プロジェクト内の依存（別モジュールの出力）のクラスのハッシュ。キーは `<クラスパスの要素>!/<クラスのパス>`（ADR-075）。 */
    val projectClasses: Map<String, String> = emptyMap(),
)

@InternalAnalysisCodegenApi
public enum class OutputDependencyKind { Isolating, Aggregating, All }

@InternalAnalysisCodegenApi
@Serializable
public data class OutputRecord(
    /** `<kotlin|java|resources>/<出力ルートからの相対パス>`。 */
    val outputPath: String,
    val processorName: String,
    val kind: OutputDependencyKind,
    /**
     * 依存するソース。ソースは rootDir 相対のパス、生成物は `@out:<outputPath>`（生成物から生成物への依存。INC-17）。
     * [OutputDependencyKind.All] は空。
     */
    val sources: Set<String>,
    val externalInputs: Set<String>,
    /** 出力の内容のハッシュ。出力ディレクトリが手で書き換えられていないかを確かめる。空なら確かめない。 */
    val contentHash: String = "",
)

@InternalAnalysisCodegenApi
public sealed interface IncrementalPlan {
    /** 全件処理。[reason] は診断に出す。 */
    public data class Full(val reason: String) : IncrementalPlan

    public data class Incremental(
        /** ラウンド 1 の `newFiles` に入れるソース（今回あるものだけ）。 */
        val dirtySources: Set<String>,
        /** 前回にもあって内容が変わったソース。 */
        val changedSources: Set<String>,
        /** 前回あって今回消えたソース。 */
        val removedSources: Set<String>,
        /** 今回 Processor が作り直さなければ消す出力（`outputPath`）。それ以外の出力は前回のまま残す。 */
        val staleOutputs: Set<String>,
    ) : IncrementalPlan
}

@InternalAnalysisCodegenApi
public interface IncrementalState {
    public val snapshot: InputSnapshot
    public val outputs: List<OutputRecord>
}

@InternalAnalysisCodegenApi
@Serializable
public data class StoredState(
    override val snapshot: InputSnapshot,
    override val outputs: List<OutputRecord>,
) : IncrementalState

@InternalAnalysisCodegenApi
public class DirtyFileCalculator {
    /**
     * 前回の状態と今回の入力から、処理の計画を立てる（ADR-015 の「増分ビルドでの処理の流れ」）。
     *
     * [extraDirty] は変わった・増えたソースと消えたソースから、追加で dirty にするソースを返す（クラスパスの変化、Bridge の Lookup 追跡など）。
     * 追跡できず全件処理が必要なら null。
     *
     * [anyChangeAggregators] は、`aggregating` な出力を「どれかの入力が変わったら」作り直す Processor の名前（KSP Bridge。ADR-091）。
     */
    public fun plan(
        previous: IncrementalState?,
        current: InputSnapshot,
        anyChangeAggregators: Set<String> = emptySet(),
        extraDirty: (changed: Set<String>, removed: Set<String>) -> Set<String>?,
    ): IncrementalPlan {
        if (previous == null) return IncrementalPlan.Full("前回の増分キャッシュが無い")
        val before = previous.snapshot
        if (before.globalFingerprint != current.globalFingerprint) {
            return IncrementalPlan.Full("クラスパス・コンパイラオプション・Processor・オプション・バージョンのどれかが変わった")
        }
        val added = current.sources.keys - before.sources.keys
        val removed = before.sources.keys - current.sources.keys
        val modified = current.sources.filter { (path, hash) -> before.sources[path]?.let { it != hash } == true }.keys
        val externalChanged =
            before.externalInputs.keys
                .filter { before.externalInputs[it] != current.externalInputs[it] }
                .toSet()
        val touchedByInput = added + modified
        val extra = extraDirty(touchedByInput, removed) ?: return IncrementalPlan.Full("変更の影響を追跡できない")
        val extraSources = extra.filter { it in current.sources }.toSet()

        val outputs = previous.outputs
        val stale = linkedSetOf<String>()
        val dirty = linkedSetOf<String>()
        dirty += touchedByInput
        dirty += extraSources
        // 出力が依存するソースが「触られた」かの判定に使う。dirty になったソースも入れる（その出力は作り直すため）
        val touched = linkedSetOf<String>()
        touched += touchedByInput
        touched += removed
        touched += extraSources
        val scopeChanged = added.isNotEmpty() || removed.isNotEmpty()

        fun affected(o: OutputRecord): Boolean {
            if (o.externalInputs.any { it in externalChanged }) return true
            if (o.sources.any { it.startsWith(GENERATED_PREFIX) && it.removePrefix(GENERATED_PREFIX) in stale }) return true
            return when (o.kind) {
                OutputDependencyKind.All -> touched.isNotEmpty()
                OutputDependencyKind.Aggregating ->
                    if (o.processorName in anyChangeAggregators) {
                        touched.isNotEmpty()
                    } else {
                        scopeChanged || o.sources.any { it in touched }
                    }
                OutputDependencyKind.Isolating -> o.sources.any { it in touched }
            }
        }

        // 変わったソース → それに依存する出力 → その出力が依存する他のソース、を閉包になるまで辿る
        var progress = true
        while (progress) {
            progress = false
            for (o in outputs) {
                if (o.outputPath in stale || !affected(o)) continue
                stale += o.outputPath
                progress = true
                val others =
                    if (o.kind == OutputDependencyKind.All) {
                        current.sources.keys
                    } else {
                        o.sources.filter { !it.startsWith(GENERATED_PREFIX) && it in current.sources }
                    }
                dirty += others
                touched += others
            }
        }
        return IncrementalPlan.Incremental(
            dirtySources = dirty.toSet(),
            changedSources = modified,
            removedSources = removed,
            staleOutputs = stale,
        )
    }

    public companion object {
        /** [OutputRecord.sources] で生成物を指す接頭辞。 */
        public const val GENERATED_PREFIX: String = "@out:"
    }
}

/** `build/analysisCodeGen/caches/<unit>/` の読み書き。形式の番号とバージョンが違えば読まない（ADR-015）。 */
@InternalAnalysisCodegenApi
public class PersistentCache(public val dir: File) {
    private val file: File get() = File(dir, STATE_FILE)

    /** 保存されている状態。無い・壊れている・[expectedFormat] と違うときは null。 */
    public fun load(expectedFormat: String): IncrementalState? {
        if (!file.isFile) return null
        return runCatching {
            val stored = JSON.decodeFromString(Envelope.serializer(), file.readText())
            if (stored.format != expectedFormat) null else stored.state
        }.getOrNull()
    }

    /** 一時ファイルに書いてから置き換える（途中で止まっても前回の状態が壊れない）。 */
    public fun save(
        format: String,
        state: IncrementalState,
    ) {
        dir.mkdirs()
        val stored = StoredState(state.snapshot, state.outputs)
        val tmp = File(dir, "$STATE_FILE.tmp")
        tmp.writeText(JSON.encodeToString(Envelope.serializer(), Envelope(format, stored)))
        java.nio.file.Files.move(
            tmp.toPath(),
            file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
    }

    @Serializable
    private class Envelope(val format: String, val state: StoredState)

    private companion object {
        const val STATE_FILE = "state.json"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
