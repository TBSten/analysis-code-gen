@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.engine

import me.tbsten.analysis.code.gen.engine.spi.EngineProcessor
import me.tbsten.analysis.code.gen.engine.spi.IncrementalInputs
import me.tbsten.analysis.code.gen.engine.spi.IncrementalParticipant
import me.tbsten.analysis.code.gen.incremental.DirtyFileCalculator
import me.tbsten.analysis.code.gen.incremental.Hashes
import me.tbsten.analysis.code.gen.incremental.IncrementalPlan
import me.tbsten.analysis.code.gen.incremental.IncrementalState
import me.tbsten.analysis.code.gen.incremental.InputSnapshot
import me.tbsten.analysis.code.gen.incremental.OutputRecord
import me.tbsten.analysis.code.gen.incremental.PersistentCache
import me.tbsten.analysis.code.gen.incremental.ProjectClassChange
import me.tbsten.analysis.code.gen.incremental.StoredState
import me.tbsten.analysis.code.gen.model.ExecutionUnitModel
import me.tbsten.analysis.code.gen.model.ProcessingScopeModel
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.processor.OptionImpact
import java.io.File

/**
 * 1 実行単位の増分処理の判断（ADR-015・075）。入力のスナップショットを作り、前回の永続キャッシュと比べて計画を立てる。
 *
 * 全件処理に落とす条件: 増分を使わない指定、Level 2 に未対応の Processor、前回の commit が途中で止まった、出力が記録とずれている、
 * キャッシュが無い・形式が違う、[InputSnapshot.globalFingerprint] が変わった。
 */
internal class UnitIncremental(
    private val model: ProjectModel,
    private val unit: ExecutionUnitModel,
    private val owner: String,
    private val rootDir: File,
    private val frameworkVersion: String,
    private val calculator: DirtyFileCalculator,
) {
    private val cache = PersistentCache(File(rootDir, unit.cacheDir))

    /** 前回の状態。形式が違う・壊れているときは null。 */
    val previous: IncrementalState? by lazy { cache.load(FORMAT) }

    class Decision(
        val plan: IncrementalPlan,
        val snapshot: InputSnapshot,
    )

    private val compilation = model.compilations.firstOrNull { it.name == unit.analysisCompilation }

    /** 増分処理に参加する Processor（Bridge の名前の参照の追跡など。ADR-088）と、その状態の置き場。 */
    private class Participant(
        val processor: EngineProcessor,
        val participant: IncrementalParticipant,
        val stateDir: File,
        /** load が失敗した。追跡できないので増分にしない。 */
        var broken: Boolean = false,
    )

    private var participants: List<Participant> = emptyList()

    /** Processing Scope の SourceSet（own か、dependsOn を遡ったもの）。 */
    private val scopeSourceSets: List<String> by lazy {
        if (unit.processingScope == ProcessingScopeModel.IncludeDependsOn) listOf(owner) + ancestors(owner) else listOf(owner)
    }

    private fun ancestors(sourceSet: String): List<String> {
        val result = linkedSetOf<String>()
        val queue =
            ArrayDeque(
                model.sourceSets
                    .firstOrNull { it.name == sourceSet }
                    ?.dependsOn
                    .orEmpty(),
            )
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (next != sourceSet && result.add(next)) {
                queue.addAll(
                    model.sourceSets
                        .firstOrNull { it.name == next }
                        ?.dependsOn
                        .orEmpty(),
                )
            }
        }
        return result.toList()
    }

    private fun resolve(path: String): File = File(path).let { if (it.isAbsolute) it else File(rootDir, path) }

    private val rootRelative = RootRelative(rootDir)

    private fun relative(file: File): String =
        file.absoluteFile.let { abs ->
            rootRelative.fast(abs.invariantSeparatorsPath)
                ?: if (abs.startsWith(rootDir)) abs.relativeTo(rootDir).invariantSeparatorsPath else abs.invariantSeparatorsPath
        }

    private fun sourceFiles(roots: List<String>): List<File> =
        roots
            .map(::resolve)
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in SOURCE_EXTENSIONS }.toList() }
            .distinct()
            .map { it to relative(it) } // ⭐️ sortedBy は比べるたびに selector を呼ぶので、先に 1 回だけ求める
            .sortedBy { it.second }
            .map { it.first }

    /** 外から見えるクラスパスの要素のうち、プロジェクト内の依存（キー → ファイル）。 */
    private fun projectEntries(): Map<String, File> =
        ((compilation?.projectClasspath.orEmpty()) + (compilation?.friendPaths.orEmpty()))
            .distinct()
            .associateWith(::resolve)

    fun decide(
        processors: List<EngineProcessor>,
        outputs: OutputTransaction,
        forceFull: Boolean,
    ): Decision {
        val inScope =
            sourceFiles(model.sourceSets.filter { it.name in scopeSourceSets }.flatMap { it.kotlinSourceRoots + it.javaSourceRoots })
        val sources = inScope.associate { relative(it) to Hashes.ofFile(it) }
        val projectEntries = projectEntries()
        val projectClasses = ProjectClassChange.classHashes(projectEntries)
        val externalInputs =
            previous
                ?.outputs
                .orEmpty()
                .flatMap { it.externalInputs }
                .distinct()
                .associateWith(outputs::externalHash)
        val current =
            InputSnapshot(
                sources = sources.toSortedMap(),
                globalFingerprint = fingerprint(processors, projectEntries.keys),
                externalInputs = externalInputs.toSortedMap(),
                projectClasses = projectClasses,
            )
        val prev = previous
        participants = loadParticipants(processors, current)
        val plan: IncrementalPlan =
            when {
                forceFull -> IncrementalPlan.Full("増分を使わない指定（--rerun-tasks など）")
                processors.any { !it.supportsLevel2 } ->
                    IncrementalPlan.Full("Level 2 に未対応の Processor（${processors.filter { !it.supportsLevel2 }.joinToString { it.name }}）がある")
                outputs.hasInterruptedCommit() -> IncrementalPlan.Full("前回の commit が途中で止まった（ADR-014）")
                prev != null && outputs.mismatchedOutputs(prev.outputs).isNotEmpty() ->
                    IncrementalPlan.Full("出力が前回の記録と違う: ${outputs.mismatchedOutputs(prev.outputs).take(3).joinToString()}")
                else ->
                    calculator.plan(
                        prev,
                        current,
                        processors.filter { it.aggregatingOnAnyChange }.map { it.name }.toSet(),
                    ) { changed, removed ->
                        val byClasspath = classpathDirty(prev!!, current, projectEntries, changed + removed)
                        val byParticipants = participantDirty(changed, removed)
                        if (byClasspath == null || byParticipants == null) null else byClasspath + byParticipants
                    }
            }
        return Decision(plan, current)
    }

    /** 参加する Processor に前回の状態を読ませる。読めなかったものは追跡できない扱いにする。 */
    private fun loadParticipants(
        processors: List<EngineProcessor>,
        current: InputSnapshot,
    ): List<Participant> {
        val inputs =
            object : IncrementalInputs {
                override val sources: Set<String> = current.sources.keys

                override fun read(path: String): String? =
                    if (path in sources) {
                        // ⭐️ readText は 1 ファイルで 8KB 級のバッファを何本も作る。1,000 ファイルで GC の負荷になるので 1 回の読みで済ませる（MEM-03）
                        runCatching {
                            String(
                                java.nio.file.Files
                                    .readAllBytes(resolve(path).toPath()),
                                Charsets.UTF_8,
                            )
                        }.getOrNull()
                    } else {
                        null
                    }

                override fun hashOf(path: String): String? = current.sources[path]
            }
        return processors.mapNotNull { p ->
            val participant = p.incremental ?: return@mapNotNull null
            val dir = File(File(File(rootDir, unit.cacheDir), PARTICIPANTS_DIR), p.name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
            Participant(p, participant, dir).also { entry ->
                entry.broken = runCatching { participant.load(dir, inputs) }.isFailure
            }
        }
    }

    /** 参加する Processor が追加で dirty にするソース。どれかが追跡できなければ null（全件処理）。 */
    private fun participantDirty(
        changed: Set<String>,
        removed: Set<String>,
    ): Set<String>? {
        val result = linkedSetOf<String>()
        for (entry in participants) {
            if (entry.broken) return null
            val extra = runCatching { entry.participant.expandDirtyFiles(changed, removed) }.getOrNull() ?: return null
            result += extra
        }
        return result
    }

    /** プロジェクト内の依存が変わったとき、その名前を参照するソースを dirty にする。追えなければ null（全件処理）。 */
    private fun classpathDirty(
        previous: IncrementalState,
        current: InputSnapshot,
        entries: Map<String, File>,
        @Suppress("UNUSED_PARAMETER") touched: Set<String>,
    ): Set<String>? {
        val names = ProjectClassChange.affectedNames(previous.snapshot.projectClasses, current.projectClasses, entries) ?: return null
        if (names.isEmpty()) return emptySet()
        return current.sources.keys
            .filter { path -> ProjectClassChange.mentions(resolve(path).readText(), names) }
            .toSet()
    }

    /** 次回に使う状態。[records] は今回の出力の記録。外部入力のハッシュは保存時のものにする。 */
    fun nextState(
        decision: Decision,
        records: List<OutputRecord>,
        outputs: OutputTransaction,
    ): IncrementalState {
        val external =
            records
                .flatMap { it.externalInputs }
                .distinct()
                .associateWith(outputs::externalHash)
                .toSortedMap()
        return StoredState(decision.snapshot.copy(externalInputs = external), records)
    }

    fun save(state: IncrementalState) {
        cache.save(FORMAT, state)
        participants.forEach { entry -> runCatching { entry.participant.save(entry.stateDir) } }
    }

    /**
     * 変わったら全件処理にするものの指紋。バージョン、ライブラリのクラスパス（プロジェクト内の依存は別に追う）、コンパイラオプション、
     * Processor の JAR、`Full` の（宣言の無い）オプション、Scope の外から見えるソース・上流の生成物。
     */
    private fun fingerprint(
        processors: List<EngineProcessor>,
        projectEntryKeys: Set<String>,
    ): String {
        val parts = mutableListOf<String>()
        parts += "format=$FORMAT"
        parts += "acg=$frameworkVersion"
        parts += "analysis=${model.analysis.analysisApiVersion}"
        parts += "unit=${unit.name}/${unit.kind}/${unit.processingScope}"
        compilation?.let { c ->
            parts += "options=${c.compilerOptions}"
            parts += "jdk=${c.jdkHome}"
            parts += "platform=${c.platform}"
            c.classpath
                .filter { it !in projectEntryKeys }
                .forEach { parts += "cp=${File(it).name}:${Hashes.ofEntry(resolve(it))}" }
        }
        unit.processors.forEach { p ->
            parts += "processor=${p.component}"
            p.classpath.forEach { parts += "pcp=${File(it).name}:${Hashes.ofEntry(resolve(it))}" }
        }
        unit.options
            .filterKeys { !it.startsWith(UnitRun.RESERVED_PREFIX) }
            .toSortedMap()
            .forEach { (key, value) ->
                val impact = processors.map { it.optionImpact(key) }.maxByOrNull { it.ordinal } ?: OptionImpact.Full
                if (impact == OptionImpact.Full) parts += "opt=$key=$value"
            }
        // Scope の外から見えるソース（dependsOn の上流）と、上流の生成物。変わると影響を追えないので全件処理にする
        val outside = model.sourceSets.filter { it.name !in scopeSourceSets && it.name in visibleSourceSets() }
        sourceFiles(outside.flatMap { it.kotlinSourceRoots + it.javaSourceRoots })
            .forEach { parts += "ctx=${relative(it)}:${Hashes.ofFile(it)}" }
        sourceFiles(
            model.sourceSets.filter { it.name in visibleSourceSets() }.flatMap { it.upstreamGeneratedRoots },
        ).forEach { parts += "up=${relative(it)}:${Hashes.ofFile(it)}" }
        return Hashes.combine(parts)
    }

    private fun visibleSourceSets(): Set<String> = (listOf(owner) + ancestors(owner)).toSet()

    companion object {
        /** 永続キャッシュの形式。上げると、古いキャッシュは読まれず全件処理になる（INC-15）。 */
        const val FORMAT: String = "acg-incremental-2"
        private const val PARTICIPANTS_DIR = "participants"
        val SOURCE_EXTENSIONS = setOf("kt", "java", "kts")
    }
}
