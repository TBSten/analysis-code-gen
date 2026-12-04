package me.tbsten.analysis.code.gen.gradle

import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.logging.Logging
import org.gradle.api.provider.Property
import org.gradle.workers.WorkAction
import org.gradle.workers.WorkParameters
import java.lang.reflect.InvocationTargetException
import java.util.function.BiConsumer

/**
 * Worker の中でエンジンを動かす（ADR-016、ADR-063、ADR-084）。
 *
 * - [WorkerIsolation.ClassLoader]: Gradle の隔離 Worker は実行ごとに ClassLoader を作り直すので使わず、`EngineClassLoaderPool` から
 *   エンジンと AA を含む ClassLoader を借りる。同じ daemon の次のビルドで再利用される（CCH-04）
 * - [WorkerIsolation.Process]: Worker のプロセスのクラスパス（エンジンと AA を含む）でそのまま動かす
 *
 * gradle-plugin はエンジンを import しない（ADR-012、GRD-21）ので、入口 `EngineEntryPoint.run(modelJson, unitName, forceFull, log)` を
 * リフレクションで呼ぶ。受け渡しは JDK の型だけにし、ClassLoader をまたいでも型がずれないようにする。
 */
public abstract class AnalysisCodegenWorkAction : WorkAction<AnalysisCodegenWorkAction.Parameters> {
    public interface Parameters : WorkParameters {
        public val modelFile: RegularFileProperty
        public val unitName: Property<String>
        public val forceFull: Property<Boolean>
        public val isolation: Property<String>

        /** [WorkerIsolation.ClassLoader] のとき、エンジンと AA を含む ClassLoader の元になるクラスパス。 */
        public val engineClasspath: ConfigurableFileCollection

        /** 再利用する ClassLoader の持ち主（ビルドのルートプロジェクトのディレクトリ）。 */
        public val buildRoot: Property<String>
    }

    override fun execute() {
        val unit = parameters.unitName.get()
        val logger = Logging.getLogger(AnalysisCodegenWorkAction::class.java)
        val isolation = parameters.isolation.get()
        val lease =
            if (isolation == WorkerIsolation.ClassLoader.name) {
                EngineClassLoaderPool.acquire(parameters.buildRoot.get(), parameters.engineClasspath.files.toList(), unitName = unit)
            } else {
                null
            }
        val loader = lease?.loader ?: AnalysisCodegenWorkAction::class.java.classLoader
        // ADR-039: Worker と ClassLoader の再利用を --info で追えるようにする
        logger.info(
            "analysisCodeGen[$unit]: engineClassLoader=${Integer.toHexString(System.identityHashCode(loader))} " +
                "reused=${lease?.reused ?: false} worker=${isolation.replaceFirstChar { it.lowercaseChar() }}",
        )
        val thread = Thread.currentThread()
        val previousContext = thread.contextClassLoader
        // Processor や AA が ServiceLoader で探すとき、エンジンの ClassLoader から見えるようにする
        thread.contextClassLoader = loader
        var keep = true
        try {
            run(loader, unit, logger)
        } catch (e: Throwable) {
            // エンジンが想定外の例外で止まった。状態が分からないので ClassLoader は返さず捨てる
            keep = false
            throw e
        } finally {
            thread.contextClassLoader = previousContext
            if (keep) lease?.close() else lease?.discard()
        }
    }

    private fun run(
        loader: ClassLoader,
        unit: String,
        logger: org.gradle.api.logging.Logger,
    ) {
        val entry =
            try {
                Class.forName(ENTRY_POINT, true, loader)
            } catch (e: ClassNotFoundException) {
                throw GradleException("analysisCodeGen: エンジンの入口 $ENTRY_POINT が Worker のクラスパスに無い", e)
            }
        val run =
            entry.getMethod(
                "run",
                String::class.java,
                String::class.java,
                Boolean::class.javaPrimitiveType,
                BiConsumer::class.java,
            )
        val log =
            BiConsumer<String, String> { severity, line ->
                when (severity) {
                    "error" -> logger.error("e: $line")
                    "warning" -> logger.warn("w: $line")
                    "lifecycle" -> logger.lifecycle(line)
                    "debug" -> logger.debug(line)
                    else -> logger.info("i: $line")
                }
            }
        val modelJson =
            parameters.modelFile
                .get()
                .asFile
                .readText()
        val success =
            try {
                run.invoke(null, modelJson, unit, parameters.forceFull.get(), log) as Boolean
            } catch (e: InvocationTargetException) {
                throw GradleException("analysisCodeGen[$unit]: エンジンが例外で止まった: ${e.targetException}", e.targetException)
            }
        if (!success) {
            throw GradleException("analysisCodeGen[$unit]: 処理に失敗した（上の e: の診断を見る）")
        }
    }

    private companion object {
        const val ENTRY_POINT = "me.tbsten.analysis.code.gen.engine.EngineEntryPoint"
    }
}
