package me.tbsten.analysis.code.gen.port.dagger

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.CodegenLogger
import me.tbsten.analysis.code.gen.processor.Dependencies
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.psi.KtFile

// 参考: google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/{ComponentProcessor,KspComponentProcessor}.java
//   Dagger の処理の流れ: `@Inject`・`@Provides` ごとに Factory を作り、`@Component` ごとに束縛グラフを解いて `Dagger<コンポーネント>` を作る。
//   ラウンドごとに新しいファイルの宣言をためる。コンポーネントは、必要な束縛がそろったラウンドで作る（Factory の出力は同じラウンドで作る）。

internal class DaggerNativeProcessor(
    private val logger: CodegenLogger,
) : AnalysisCodegenProcessor {
    private val registry = Registry()
    private val pending = ArrayList<ComponentModel>()
    private val pendingMessages = LinkedHashMap<ComponentModel, String>()

    override fun process(context: AnalysisCodegenRoundContext) {
        val files = if (context.round == 1) context.allFiles else context.newFiles
        analyze(context.sourceSet.module) {
            val knownBefore = registry.components.toSet()
            DaggerResolver(this, logger).read(files, registry)
            pending += registry.components.filter { it !in knownBefore }
        }

        for (inject in registry.injectClasses.values) {
            if (!registry.generatedFactories.add("inject:${inject.name}")) continue
            write(context, FactoryGenerator.forInject(inject), Dependencies.isolating(inject.file))
        }
        for (method in registry.provides) {
            if (!registry.generatedFactories.add("provides:${method.module}.${method.name}")) continue
            write(context, FactoryGenerator.forProvides(method), Dependencies.isolating(method.file))
        }

        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val component = iterator.next()
            when (val result = DaggerGraph.resolve(component, registry)) {
                is GraphResult.Ok -> {
                    val files = LinkedHashSet<KtFile>()
                    files += component.file
                    result.used.forEach { binding ->
                        when (binding) {
                            is Binding.Inject -> files += binding.injectClass.file
                            is Binding.Provides -> files += binding.method.file
                            is Binding.Instance, is Binding.Binds -> Unit
                        }
                    }
                    // モジュールに書いたメソッドは、使われていなくても束縛の候補なので、依存に含める
                    registry.provides.filter { it.module in component.modules }.forEach { files += it.file }
                    registry.binds.filter { it.module in component.modules }.forEach { files += it.file }
                    write(context, ComponentGenerator.generate(component, result.graph), Dependencies.aggregating(files))
                    iterator.remove()
                    pendingMessages.remove(component)
                }
                is GraphResult.Missing -> pendingMessages[component] = result.message
                is GraphResult.Invalid -> {
                    logger.error(result.message, component.psi)
                    iterator.remove()
                    pendingMessages.remove(component)
                }
            }
        }
    }

    override fun finish() {
        // 最後のラウンドまで束縛がそろわなかったコンポーネント
        for ((component, message) in pendingMessages) logger.error(message, component.psi)
    }

    private fun write(
        context: AnalysisCodegenRoundContext,
        java: GeneratedJava,
        dependencies: Dependencies,
    ) {
        context.codeGenerator.generateJava(java.packageName, java.name, dependencies, java.content)
    }
}
