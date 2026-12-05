@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.engine

import me.tbsten.analysis.code.gen.analysis.AnalysisEnvironment
import me.tbsten.analysis.code.gen.analysis.AnalysisLifetimePolicy
import me.tbsten.analysis.code.gen.analysis.ModuleId
import me.tbsten.analysis.code.gen.analysis.SourceChangeSet
import me.tbsten.analysis.code.gen.analysis.SourceFileId
import me.tbsten.analysis.code.gen.engine.OutputTransaction.Companion.dirName
import me.tbsten.analysis.code.gen.engine.spi.EngineProcessor
import me.tbsten.analysis.code.gen.engine.spi.OutputKind
import me.tbsten.analysis.code.gen.engine.spi.ProcessorComponent
import me.tbsten.analysis.code.gen.incremental.IncrementalPlan
import me.tbsten.analysis.code.gen.model.DeferredSeverityModel
import me.tbsten.analysis.code.gen.model.ExecutionUnitModel
import me.tbsten.analysis.code.gen.model.KspProcessingModeModel
import me.tbsten.analysis.code.gen.model.PlatformKind
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.model.UnitKind
import me.tbsten.analysis.code.gen.processor.DeferredSymbol
import me.tbsten.analysis.code.gen.processor.ExecutionUnit
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import java.io.File

/**
 * 1 実行単位の 1 回の実行（ADR-013・014）。
 *
 * Processor の作成 → ラウンド（全 Processor の process → Validate → Round Commit → 解析環境へ反映）を新しいファイルが
 * 無くなるまで繰り返す → 残った deferred の判定 → finish → Build Commit。どこかで error が出たら onError を呼び、出力は前回のまま。
 */
internal class UnitRun(
    private val components: EngineComponents,
    private val model: ProjectModel,
    private val unit: ExecutionUnitModel,
    private val extraComponents: List<ProcessorComponent>,
    private val forceFull: Boolean = false,
    private val shareProcessorClassLoaders: Boolean = false,
) {
    private val rootDir = File(model.rootDir)
    private val frameworkVersion: String =
        UnitRun::class.java.`package`?.implementationVersion ?: "0.0.0-dev"
    private val diagnostics = DiagnosticCollector(rootDir, frameworkVersion)
    private val outputs = OutputTransaction(rootDir, unit, diagnostics)

    private val compilationModel = model.compilations.firstOrNull { it.name == unit.target && unit.kind == UnitKind.Compilation }

    /** 生成物の所有者となる SourceSet（Compilation 単位では default SourceSet。ADR-013）。 */
    private val owner: String = compilationModel?.defaultSourceSet ?: unit.target

    private val incremental = UnitIncremental(model, unit, owner, rootDir, frameworkVersion, components.dirtyFileCalculator)

    private val executionUnit: ExecutionUnit =
        if (unit.kind == UnitKind.Compilation) CompilationUnitImpl(unit.name) else SourceSetUnitImpl(unit.name)

    /** Processor に渡すオプション。`analysisCodeGen.` で始まる予約キーは渡さない（ADR-013）。 */
    private val processorOptions: Map<String, String> = unit.options.filterKeys { !it.startsWith(RESERVED_PREFIX) }

    private var rounds = 0

    /** defer を呼んだ場所（DeferredSymbol は同じインスタンスがラウンドをまたいで持ち越される）。 */
    private val deferOrigins: MutableMap<DeferredSymbol, String> = java.util.Collections.synchronizedMap(java.util.IdentityHashMap())

    /** 作れた Processor（失敗時に onError を呼ぶ相手）。 */
    private val processors = mutableListOf<EngineProcessor>()

    private val kspBridgeConfig = model.analysis.kspBridge

    /** Bridge が Compatible モードか（KSP2 と同じく Compilation 相当のソースを KSP Processor に見せる。ADR-077）。 */
    private val kspCompatible: Boolean get() = kspBridgeConfig?.processingMode == KspProcessingModeModel.Compatible

    /** [processors] のうち KSP の Provider から作ったもの（Bridge。ADR-077）。 */
    private val kspProcessors: MutableSet<EngineProcessor> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())

    /** 解析環境を開くのにかかった時間（ミリ秒。観察ログ用）。 */
    private var environmentOpenMillis = 0L

    /** 実行単位の処理を始めた時刻（観察ログ用。[System.nanoTime]）。 */
    private var startedNanos = 0L

    /** 実行単位の処理を始めたときの、このスレッドの CPU 時間（ナノ秒。観察ログ用）。壁時計はランナーの負荷でぶれるので、手元の比較にはこちらを使う。 */
    private var startedCpuNanos = 0L

    fun run(): EngineResult {
        val started = System.nanoTime()
        startedNanos = started
        startedCpuNanos = currentThreadCpuNanos()
        outputs.prepare()
        val env =
            try {
                components.analysisEnvironmentFactory.create(model, unit.name)
            } catch (t: Throwable) {
                diagnostics.exception(null, "解析環境の作成", t)
                return fail()
            }
        environmentOpenMillis = (System.nanoTime() - started) / 1_000_000
        return try {
            env
                .use {
                    try {
                        runWith(it).also { result -> if (!result.success) it.invalidate() }
                    } catch (t: Throwable) {
                        it.invalidate()
                        throw t
                    }
                }
        } catch (t: Throwable) {
            // エンジン自身の不具合。Processor の例外は個別に捕まえているので、ここに来るのは想定外のもの
            diagnostics.exception(null, "analysisCodeGen のエンジン", t)
            fail()
        }
    }

    /** [name] の SourceSet に、Common 以外の SourceSet が直接・間接に `dependsOn` しているか（ADR-109）。 */
    private fun hasPlatformDependents(name: String): Boolean {
        val dependents = mutableSetOf(name)
        var changed = true
        while (changed) {
            changed = false
            for (s in model.sourceSets) {
                if (s.name !in dependents && s.dependsOn.any { it in dependents }) {
                    dependents += s.name
                    changed = true
                }
            }
        }
        return model.sourceSets.any { it.name in dependents && it.name != name && it.platform != PlatformKind.Common }
    }

    private fun runWith(env: AnalysisEnvironment): EngineResult {
        // ⭐️ ADR-039 の書式（観察ログ）。ビルドをまたいで解析環境を使い回せたか（ADR-140）
        diagnostics.report(
            Diagnostic.Severity.Info,
            "analysisCodeGen[${unit.name}]: environment=${env.sessionOrigin} openMs=$environmentOpenMillis",
            null,
        )
        val ownerModule = ModuleId(owner)
        val access = AnalysisAccessImpl(env, ownerModule, hasPlatformDependents(owner))
        createProcessors(access)
        if (diagnostics.hasErrors) return fail()
        val processorsReadyNanos = System.nanoTime()
        val ordered = orderProcessors(processors.toList())
        val decision = incremental.decide(processors.toList(), outputs, forceFull)
        val firstRound = prepareIncremental(decision)
        writeKspIncrementalLog()

        val conflicts = DeclarationConflicts(env, diagnostics)
        val roots = RoundFiles.rootsOf(model, OutputKind.entries.map(outputs::stagingRootPath))
        val maxRounds = model.analysis.maxRounds
        var previousGenerated: Set<String>? = null
        var pending: Map<EngineProcessor, List<DeferredSymbol>> = emptyMap()

        while (true) {
            rounds++
            val restored = restoreDeferred(env, pending)
            val files = RoundFiles(env, model, unit, owner, roots, previousGenerated, firstRound)
            // Compatible モードの KSP Processor には、KSP2 の Compilation と同じく上流の SourceSet のソースも見せる（ADR-077）
            val kspFiles =
                if (kspProcessors.isNotEmpty() && kspCompatible) {
                    RoundFiles(env, model, unit, owner, roots, previousGenerated, firstRound, widenToVisible = true)
                } else {
                    files
                }
            val sourceSet = files.sourceSetContext(owner)
            val compilation =
                compilationModel?.let { c ->
                    CompilationContextImpl(c.targetName, c.compilationName, c.sourceSets.map(files::sourceSetContext), sourceSet)
                }
            val defers = linkedMapOf<EngineProcessor, List<DeferredSymbol>>()
            for (processor in ordered) {
                val sink = ProcessorOutputSink(processor.name, rounds, outputs)
                val native =
                    RoundContextImpl(
                        round = rounds,
                        executionUnit = executionUnit,
                        sourceSet = sourceSet,
                        compilation = compilation,
                        files = if (processor in kspProcessors) kspFiles else files,
                        logger = CodegenLoggerImpl(diagnostics, processor.name),
                        options = processorOptions,
                        deferred = restored[processor].orEmpty(),
                        sink = sink,
                        deferOrigins = deferOrigins,
                    )
                try {
                    AnalysisLifetimePolicy.strict(
                        processor.lifetimeInternalPackages,
                    ) { processor.process(EngineRoundContextImpl(native, sink, access)) }
                } catch (t: Throwable) {
                    diagnostics.exception(processor.name, "ラウンド $rounds の process", t)
                } finally {
                    native.close()
                }
                native.deferredByProcessor.takeIf { it.isNotEmpty() }?.let { defers[processor] = it }
            }
            val commit =
                outputs.validateAndCommit { entries ->
                    conflicts.report(files.visibleKotlin(owner), entries)
                }
            if (commit == null || diagnostics.hasErrors) return fail()
            pending = defers

            val newSources = commit.added.filter { it.kind != OutputKind.Resource }
            // 新しいパスのファイルが増えたときだけ次のラウンドに進む（ADR-014）
            if (newSources.isEmpty()) break
            if (rounds >= maxRounds) {
                reportMaxRounds(env, maxRounds, commit, pending)
                return fail()
            }
            env.applyChanges(
                SourceChangeSet(
                    module = ownerModule,
                    added = newSources.associate { SourceFileId(outputs.stagingPath(it)) to it.content.toString(Charsets.UTF_8) },
                    modified = emptyMap(),
                    removed = emptySet(),
                ),
            )
            previousGenerated = newSources.filter { it.kind == OutputKind.Kotlin }.map { outputs.stagingPath(it) }.toSet()
        }

        reportUnresolvedDeferred(env, pending)
        if (diagnostics.hasErrors) return fail()
        val roundsDoneNanos = System.nanoTime()

        for (processor in ordered) {
            try {
                AnalysisLifetimePolicy.strict(processor.lifetimeInternalPackages) {
                    processor.finish(EngineFinishContextImpl(ProcessorOutputSink(processor.name, rounds, outputs)))
                }
            } catch (t: Throwable) {
                diagnostics.exception(processor.name, "finish", t)
            }
        }
        // finish 中の生成（Bridge の KSP 互換だけ）は解析対象にせず、出力にだけ入れる（ADR-017）
        if (outputs.validateAndCommit() == null || diagnostics.hasErrors) {
            outputs.discard()
            return result(success = false, generated = emptyList())
        }
        val knownPrevious =
            incremental.previous
                ?.outputs
                .orEmpty()
                .map { it.outputPath }
                .toSet()
        val generated =
            outputs.buildCommit(knownPrevious) {
                // 出力を入れ替えたあと、journal を消す前に増分キャッシュを書く（ADR-014。途中で止まれば journal が残り、次回は全件処理）
                incremental.save(incremental.nextState(decision, outputs.records(), outputs))
            }
        // ⭐️ ADR-039 の書式（観察ログ）。どこに時間がかかったか（環境を開く・Processor を作る・ラウンド・出力の確定）
        val now = System.nanoTime()
        diagnostics.report(
            Diagnostic.Severity.Info,
            "analysisCodeGen[${unit.name}]: elapsedMs=${(now - startedNanos) / 1_000_000} openMs=$environmentOpenMillis " +
                "processorsMs=${(processorsReadyNanos - startedNanos) / 1_000_000 - environmentOpenMillis} " +
                "roundsMs=${(roundsDoneNanos - processorsReadyNanos) / 1_000_000} commitMs=${(now - roundsDoneNanos) / 1_000_000} " +
                "rounds=$rounds cpuMs=${(currentThreadCpuNanos() - startedCpuNanos) / 1_000_000}",
            null,
        )
        return result(success = true, generated = generated)
    }

    /**
     * 増分処理の計画を実行に反映する。増分なら、作り直さない前回の出力を引き継いでラウンド 1 の入力（dirty なソース）を返す。
     * 全件処理なら null（前回の出力は引き継がない）。
     */
    private fun prepareIncremental(decision: UnitIncremental.Decision): RoundFiles.FirstRound? =
        when (val plan = decision.plan) {
            is IncrementalPlan.Full -> {
                if (!forceFull) {
                    // ⭐️ ADR-039 の書式（観察ログ。CCH-04 などのテストが読む）
                    diagnostics.report(
                        Diagnostic.Severity.Info,
                        "analysisCodeGen[${unit.name}]: plan=full reason=${plan.reason} dirty=${decision.snapshot.sources.size}",
                        null,
                    )
                }
                null
            }
            is IncrementalPlan.Incremental -> {
                val previousOutputs = incremental.previous!!.outputs
                outputs.retain(previousOutputs.filter { it.outputPath !in plan.staleOutputs })
                diagnostics.report(
                    Diagnostic.Severity.Info,
                    "analysisCodeGen[${unit.name}]: plan=incremental " +
                        "reason=変更 ${plan.changedSources.size} 件・削除 ${plan.removedSources.size} 件 " +
                        "dirty=${plan.dirtySources.size} staleOutputs=${plan.staleOutputs.size} retainedOutputs=${previousOutputs.size - plan.staleOutputs.size}",
                    null,
                )
                RoundFiles.FirstRound(plan.dirtySources, plan.changedSources, plan.removedSources)
            }
        }

    /** component ごとに Frontend を選んで Processor を作る（ADR-017 の Provider の選択）。 */
    private fun createProcessors(access: AnalysisAccessImpl) {
        val all =
            unit.processors.map { p ->
                ClasspathProcessorComponent(p.component, p.classpath.map { resolve(it) }, shared = shareProcessorClassLoaders)
            } + extraComponents
        for (component in all) {
            val handlers =
                components.frontends.filter { frontend ->
                    runCatching { frontend.canHandle(component) }
                        .onFailure { diagnostics.exception(component.coordinates, "${frontend.id} の Provider の判定", it) }
                        .getOrDefault(false)
                }
            if (handlers.isEmpty()) {
                if (component.hasService(KSP_SERVICE)) {
                    diagnostics.report(
                        Diagnostic.Severity.Error,
                        "${component.coordinates} は KSP の Processor だが、KSP Bridge（analysis-code-gen-ksp-bridge）が見つからない",
                        component.coordinates,
                    )
                } else {
                    diagnostics.report(
                        Diagnostic.Severity.Warning,
                        "${component.coordinates} に Processor の Provider が無いので無視する",
                        component.coordinates,
                    )
                }
                continue
            }
            val chosen = handlers.first()
            // ⭐️ ClassLoader を使い回すのは KSP の Processor だけ（KSP2 と同じ振る舞い。Native は静的な状態を持ちうるので毎回読み直す）
            if (chosen.id == KSP_FRONTEND_ID) (component as? ClasspathProcessorComponent)?.shareClassLoader()
            if (chosen.id == NativeProcessorFrontend.ID && component.hasService(KSP_SERVICE)) {
                val names = (component as? ClasspathProcessorComponent)?.serviceClassNames(KSP_SERVICE)?.joinToString(", ") ?: KSP_SERVICE
                diagnostics.report(
                    Diagnostic.Severity.Info,
                    "${component.coordinates} には Native の Provider があるので、KSP の Provider（$names）は使わない（ADR-017）",
                    component.coordinates,
                )
            }
            val environment =
                EngineProcessorEnvironmentImpl(
                    executionUnit = executionUnit,
                    options = processorOptions,
                    kotlinVersion = model.analysis.analysisApiVersion,
                    frameworkVersion = frameworkVersion,
                    analysis = access,
                    collector = diagnostics,
                    componentName = component.coordinates,
                )
            try {
                val created = chosen.create(component, environment).map(::withUniqueName)
                processors += created
                if (chosen.id == KSP_FRONTEND_ID) kspProcessors += created
            } catch (f: ProcessorFailure) {
                diagnostics.exception(f.processorName, f.phase, f)
            } catch (t: Throwable) {
                diagnostics.exception(component.coordinates, "Processor の作成", t)
            }
        }
    }

    /**
     * KSP の `ksp.incremental.log=true` のとき、増分の判断を `<cacheDir>/incremental.log` に書く（ADR-035）。
     * 先頭に効いている KSP の設定を 1 行ずつ書く。Bridge の Processor が無い実行単位では書かない。
     */
    private fun writeKspIncrementalLog() {
        val config = kspBridgeConfig ?: return
        if (kspProcessors.isEmpty() || !config.incrementalLog) return
        val lines =
            buildList {
                add("ksp.incremental=${config.incremental}")
                add("ksp.incremental.log=${config.incrementalLog}")
                add(
                    if (config.incremental) {
                        "plan: 増分の判断は Level 2 の依存と名前の参照の追跡（ADR-075・088）で決める"
                    } else {
                        "plan: Full（理由: ksp.incremental=false）"
                    },
                )
                add("unit: ${unit.name}")
                add("processors: ${kspProcessors.joinToString { it.name }}")
            }
        val log = File(File(rootDir, unit.cacheDir), "incremental.log")
        log.parentFile.mkdirs()
        log.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    /**
     * 同じクラスの Processor が 2 つ以上あると、出力の持ち主（TRM-03）や診断で区別できない。2 つ目以降は名前に `#n` を足す。
     */
    private fun withUniqueName(processor: EngineProcessor): EngineProcessor {
        val count = processors.count { it.name == processor.name || it.name.startsWith("${processor.name}#") }
        if (count == 0) return processor
        val unique = "${processor.name}#${count + 1}"
        return object : EngineProcessor by processor {
            override val name: String = unique
        }
    }

    /** 登録順。`analysisCodeGen.internal.shuffleSeed` があれば順番に依存していないかを確かめるため混ぜる（DET-02）。 */
    private fun orderProcessors(list: List<EngineProcessor>): List<EngineProcessor> {
        val seed = unit.options[SHUFFLE_SEED]?.toLongOrNull() ?: return list
        return list.shuffled(kotlin.random.Random(seed))
    }

    /** 前のラウンドの deferred を新しいセッションで復元する。復元できないものは落として warning（ADR-014、DEF-03）。 */
    private fun restoreDeferred(
        env: AnalysisEnvironment,
        pending: Map<EngineProcessor, List<DeferredSymbol>>,
    ): Map<EngineProcessor, List<DeferredSymbol>> {
        if (pending.isEmpty()) return emptyMap()
        val module = env.sourceModule(ModuleId(owner))
        return pending.mapValues { (processor, list) ->
            list.filter { d ->
                val ok = runCatching { analyze(module) { d.pointer.restoreSymbol() != null } }.getOrDefault(false)
                if (!ok) {
                    diagnostics.report(
                        Diagnostic.Severity.Warning,
                        "${processor.name} が defer したシンボルを復元できないので落とす（元の宣言が消えた可能性）: ${d.pointer}${d.payload?.let {
                            "（payload: $it）"
                        } ?: ""}（defer した場所: ${deferOrigins[d] ?: "不明"}）",
                        processor.name,
                    )
                }
                ok
            }
        }
    }

    /** deferred を「Processor: FQN（payload）」の行にする。 */
    private fun describeDeferred(
        env: AnalysisEnvironment,
        pending: Map<EngineProcessor, List<DeferredSymbol>>,
    ): List<String> {
        val module = runCatching { env.sourceModule(ModuleId(owner)) }.getOrNull()
        return pending
            .flatMap { (processor, list) ->
                list.map { d ->
                    val name =
                        module?.let { m -> runCatching { analyze(m) { d.pointer.restoreSymbol()?.let(::symbolName) } }.getOrNull() }
                            ?: d.pointer.toString()
                    "${processor.name}: $name${d.payload?.let { "（payload: $it）" } ?: ""}"
                }
            }.sorted()
    }

    private fun symbolName(symbol: KaSymbol): String =
        (symbol as? KaClassLikeSymbol)?.classId?.asFqNameString()
            ?: (symbol as? KaCallableSymbol)?.callableId?.toString()
            ?: symbol.toString()

    private fun reportMaxRounds(
        env: AnalysisEnvironment,
        maxRounds: Int,
        commit: OutputTransaction.RoundCommit,
        pending: Map<EngineProcessor, List<DeferredSymbol>>,
    ) {
        val generated = commit.added.joinToString("\n") { "  ${it.processorName}: ${it.kind.dirName}/${it.relativePath}" }
        val deferred = describeDeferred(env, pending)
        val deferredText = if (deferred.isEmpty()) "" else "\n残っている deferred:\n" + deferred.joinToString("\n") { "  $it" }
        diagnostics.report(
            Diagnostic.Severity.Error,
            "ラウンド数が上限（maxRounds = $maxRounds）に達しても新しいファイルが生成され続けている。" +
                "ラウンド $rounds で生成したもの:\n$generated$deferredText",
            commit.added.firstOrNull()?.processorName,
        )
    }

    /** 新しいファイルが無いのに deferred が残った（ADR-014、DEF-04）。既定は error、設定で warning。 */
    private fun reportUnresolvedDeferred(
        env: AnalysisEnvironment,
        pending: Map<EngineProcessor, List<DeferredSymbol>>,
    ) {
        if (pending.values.all { it.isEmpty() }) return
        val severity =
            if (model.analysis.unresolvedDeferred == DeferredSeverityModel.Error) Diagnostic.Severity.Error else Diagnostic.Severity.Warning
        val lines = describeDeferred(env, pending)
        diagnostics.report(
            severity,
            "最終ラウンド（$rounds）の後も解決できない deferred が残った:\n" + lines.joinToString("\n") { "  $it" },
            pending.keys.singleOrNull()?.name,
        )
    }

    private fun fail(): EngineResult {
        for (processor in processors) {
            try {
                processor.onError()
            } catch (t: Throwable) {
                diagnostics.exception(processor.name, "onError", t)
            }
        }
        outputs.discard()
        return result(success = false, generated = emptyList())
    }

    private fun result(
        success: Boolean,
        generated: List<String>,
    ) = EngineResult(success, rounds, diagnostics.diagnostics, generated)

    private fun resolve(path: String): File = File(path).let { if (it.isAbsolute) it else File(rootDir, path) }

    private fun currentThreadCpuNanos(): Long =
        java.lang.management.ManagementFactory
            .getThreadMXBean()
            .let { if (it.isCurrentThreadCpuTimeSupported) it.currentThreadCpuTime else 0L }

    companion object {
        const val RESERVED_PREFIX: String = "analysisCodeGen."
        const val SHUFFLE_SEED: String = "analysisCodeGen.internal.shuffleSeed"
        const val KSP_FRONTEND_ID: String = "ksp"
        const val KSP_SERVICE: String = "com.google.devtools.ksp.processing.SymbolProcessorProvider"
    }
}
