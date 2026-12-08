@file:OptIn(InternalAnalysisCodegenApi::class, ExperimentalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.pbt

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import me.tbsten.analysis.code.gen.engine.AnalysisCodegenEngine
import me.tbsten.analysis.code.gen.enginetests.support.EngineProject
import me.tbsten.analysis.code.gen.enginetests.support.KspShapeProvider
import me.tbsten.analysis.code.gen.enginetests.support.NativeShapeProvider
import me.tbsten.analysis.code.gen.ksp.hybrid.withAnalysis
import me.tbsten.analysis.code.gen.pbt.change.ChangeHistory
import me.tbsten.analysis.code.gen.pbt.change.changeHistory
import me.tbsten.analysis.code.gen.pbt.run.acgCheckAll
import me.tbsten.analysis.code.gen.pbt.source.render
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.ExperimentalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.testfoundation.PbtSpec
import org.jetbrains.kotlin.psi.KtClassOrObject
import java.io.File
import com.google.devtools.ksp.processing.Dependencies as KspDependencies

// 増分の最重要の不変条件 FullBuild(最終入力) == IncrementalBuild(変更履歴, 最終入力) を、ランダムな変更履歴で確かめる。
// 毎時の定期実行（pbt-hourly.yml、ADR-022）で回る。PR では回帰 seed と固定 seed だけ

/** Hybrid 版（HYB-05）: クラスのメンバー数を withAnalysis（PSI）で数え、読んだファイルを Dependencies に明示する。 */
class HybridShapeProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        object : SymbolProcessor {
            private var done = false

            override fun process(resolver: Resolver): List<KSAnnotated> {
                if (done) return emptyList()
                done = true
                resolver.getNewFiles().filter { it.fileName.endsWith(".kt") }.forEach { file ->
                    file.declarations.filterIsInstance<KSClassDeclaration>().forEach { cls ->
                        val count = cls.withAnalysis { symbol -> (symbol.psi as? KtClassOrObject)?.declarations?.size ?: -1 }
                        val pkg = file.packageName.asString().ifEmpty { "shapes.root" }
                        val name = cls.simpleName.asString()
                        environment.codeGenerator.createNewFile(KspDependencies(false, file), pkg, "${name}Count").use {
                            it.write("package $pkg\n\nobject ${name}Count { val members = $count }\n".toByteArray())
                        }
                    }
                }
                return emptyList()
            }
        }
}

/** [EngineProject] のソースを、PBT の 1 状態（1 モジュール）と同じ中身にそろえる。 */
private fun EngineProject.syncTo(files: Map<String, String>) {
    File(root, "src/main").deleteRecursively()
    files.forEach { (path, content) ->
        // `<モジュール>/src/main/(kotlin|java)/...` → `src/main/(kotlin|java)/...`
        write(path.substringAfter('/'), content)
    }
}

private fun filesOf(state: me.tbsten.analysis.code.gen.pbt.change.BuildState): Map<String, String> = render(state.project).files

/** 履歴を同じエンジン（= 増分）で順に流した最終結果と、最終状態をクリーンに 1 回流した結果。 */
private fun incrementalVsClean(
    history: ChangeHistory,
    setup: EngineProject.() -> Unit,
): Pair<Map<String, String>, Map<String, String>> {
    val states = history.states()
    val incremental = EngineProject().apply(setup)
    val engine = AnalysisCodegenEngine()
    states.forEach { s ->
        incremental.syncTo(filesOf(s))
        check(incremental.run(engine).success) { "増分ビルドが失敗した" }
    }
    val clean = EngineProject().apply(setup)
    clean.syncTo(filesOf(states.last()))
    check(clean.run().success) { "クリーンビルドが失敗した" }
    return incremental.generated() to clean.generated()
}

class IncrementalPropertyTest : PbtSpec({
    case("INC-14", "ランダムな変更履歴（追加・変更・削除・移動・依存変更）のあとの増分結果が、クリーンビルドと一致する。1 時間ごとの定期実行で回す") {
        acgCheckAll("INC-14 増分 = クリーン（Native）", Arb.changeHistory()) { history ->
            val (incremental, clean) = incrementalVsClean(history) { nativeProcessor(NativeShapeProvider::class) }
            incremental shouldBe clean
        }
    }

    case("FAIL-06", "ランダムな変更履歴の途中に失敗（ラウンド 2 の error・例外・強制終了の跡）を混ぜても、失敗中の出力は前のまま、回復後の増分結果がクリーンビルドと一致する") {
        // 候補 CB-6（ADR-169）。履歴の各ステップで、ops[i].pick の値により、そのステップを一度失敗させてから同じ入力で流し直す
        FailureSwitch.injected.set(0)
        acgCheckAll("FAIL-06 失敗を混ぜた増分 = クリーン（Native）", Arb.changeHistory()) { history ->
            val states = history.states()
            val project = EngineProject().apply { nativeProcessor(FailableShapeProvider::class) }
            val engine = AnalysisCodegenEngine()
            states.forEachIndexed { i, state ->
                project.syncTo(filesOf(state))
                val pick = if (i == 0) -1 else history.ops[i - 1].pick
                if (pick >= 0 && pick % 3 == 0) {
                    val before = project.generated()
                    FailureSwitch.mode = if (pick % 2 == 0) FailureSwitch.Mode.LogError else FailureSwitch.Mode.Throw
                    val failed =
                        try {
                            project.run(engine)
                        } finally {
                            FailureSwitch.mode = FailureSwitch.Mode.None
                        }
                    // 失敗したビルドは出力を触らない（ADR-014）。ラウンド 2 に進まなかった（失敗を起こせなかった）ときは成功して更新される
                    if (!failed.success) project.generated() shouldBe before
                }
                if (pick >= 0 && pick % 5 == 1) {
                    // 強制終了（kill -9）の跡: commit の途中で止まった journal と、入れ替えの途中で欠けた出力（ADR-014）。次のビルドは全件処理する
                    File(project.root, "build/analysisCodeGen/caches/main/commit-journal").apply {
                        parentFile.mkdirs()
                        writeText("commit-start main\n")
                    }
                    project
                        .outputDir()
                        .walkTopDown()
                        .firstOrNull { it.isFile }
                        ?.delete()
                }
                check(project.run(engine).success) { "回復のビルドが失敗した（ステップ $i）" }
                File(project.root, "build/analysisCodeGen/caches/main/commit-journal").exists() shouldBe false
            }
            val clean = EngineProject().apply { nativeProcessor(FailableShapeProvider::class) }
            clean.syncTo(filesOf(states.last()))
            check(clean.run().success) { "クリーンビルドが失敗した" }
            project.generated() shouldBe clean.generated()
        }
        // 失敗が実際に混ざっていた（混ざらないまま通っただけではない）
        FailureSwitch.injected.get() shouldBeGreaterThan 0
    }

    case("BINC-04", "Bridge 版でも、ランダムな変更履歴のあとの増分結果がクリーンビルドと一致する") {
        acgCheckAll("BINC-04 増分 = クリーン（Bridge）", Arb.changeHistory()) { history ->
            val (incremental, clean) = incrementalVsClean(history) { kspProcessor(KspShapeProvider::class.java.name) }
            incremental shouldBe clean
        }
    }

    case("MIX-06", "Native と KSP を混ぜた構成でも、増分結果がクリーンビルドと一致する") {
        // 同じ出力名にならないよう、KSP 版は Hybrid の <Name>Count、Native 版は <Name>Shape を作る
        acgCheckAll("MIX-06 増分 = クリーン（Native + KSP）", Arb.changeHistory()) { history ->
            val (incremental, clean) =
                incrementalVsClean(history) {
                    nativeProcessor(NativeShapeProvider::class)
                    kspProcessor(KspCountProvider::class.java.name)
                }
            incremental shouldBe clean
        }
    }

    case("HYB-05", "Hybrid の増分（KSP 部分は自動追跡、AA 部分は明示依存）で、増分結果がクリーンビルドと一致する") {
        acgCheckAll("HYB-05 増分 = クリーン（Hybrid）", Arb.changeHistory()) { history ->
            val (incremental, clean) = incrementalVsClean(history) { kspProcessor(HybridShapeProvider::class.java.name) }
            incremental shouldBe clean
        }
    }
})

/** FAIL-06: 失敗の起こし方（ラウンド 2 で logger.error するか、例外を投げるか）。テストが入れ替える。 */
object FailureSwitch {
    enum class Mode { None, LogError, Throw }

    @Volatile var mode: Mode = Mode.None

    /** 実際に失敗を起こした回数（PBT が失敗を 1 度も混ぜずに通ってしまうのを防ぐ）。 */
    val injected =
        java.util.concurrent.atomic
            .AtomicInteger()
}

/** FAIL-06: [NativeShapeProvider] と同じ出力を作り、[FailureSwitch] が入っていればラウンド 2 で失敗する Processor。 */
class FailableShapeProvider : AnalysisCodegenProcessorProvider {
    override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor {
        val inner = NativeShapeProvider().create(environment)
        return object : AnalysisCodegenProcessor {
            override fun process(context: AnalysisCodegenRoundContext) {
                inner.process(context)
                if (context.round != 2) return
                when (FailureSwitch.mode) {
                    FailureSwitch.Mode.None -> Unit
                    FailureSwitch.Mode.LogError -> {
                        FailureSwitch.injected.incrementAndGet()
                        context.logger.error("FAIL-06: 注入した失敗")
                    }
                    FailureSwitch.Mode.Throw -> {
                        FailureSwitch.injected.incrementAndGet()
                        error("FAIL-06: 注入した例外")
                    }
                }
            }
        }
    }
}

/** MIX-06 用の KSP 版: クラスごとに `<Name>Count`（KSP API だけでメンバー数を数える）。 */
class KspCountProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        object : SymbolProcessor {
            private var done = false

            override fun process(resolver: Resolver): List<KSAnnotated> {
                if (done) return emptyList()
                done = true
                resolver.getNewFiles().filter { it.fileName.endsWith(".kt") }.forEach { file ->
                    file.declarations.filterIsInstance<KSClassDeclaration>().forEach { cls ->
                        val pkg = file.packageName.asString().ifEmpty { "shapes.root" }
                        val name = cls.simpleName.asString()
                        environment.codeGenerator.createNewFile(KspDependencies(false, file), pkg, "${name}Count").use {
                            it.write("package $pkg\n\nobject ${name}Count { val members = ${cls.declarations.count()} }\n".toByteArray())
                        }
                    }
                }
                return emptyList()
            }
        }
}
