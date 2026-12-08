package me.tbsten.analysis.code.gen.differential

import com.intellij.psi.PsiElement
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.CodegenLogger

/**
 * Native の Processor を包んで、Logger の出力を記録する（ADR-023）。[ProcessorRecorder] の Native 版。
 *
 * Logger は環境（`create` に渡す）とラウンド（`process` に渡す）のどちらからも使えるので、両方を差し替える。
 * 包むだけで振る舞いは変えない（記録して元の Logger に流す）。N はラウンドを比べないので、ラウンドごとの生成ファイルは記録しない。
 */
internal class NativeRecorder {
    private val logs = mutableListOf<DiagnosticRecord>()

    fun logs(): List<DiagnosticRecord> = synchronized(this) { logs.toList() }

    fun wrap(provider: AnalysisCodegenProcessorProvider): AnalysisCodegenProcessorProvider =
        object : AnalysisCodegenProcessorProvider {
            override fun create(environment: AnalysisCodegenProcessorEnvironment): AnalysisCodegenProcessor {
                val logger = RecordingLogger(environment.logger)
                val env =
                    object : AnalysisCodegenProcessorEnvironment by environment {
                        override val logger: CodegenLogger = logger
                    }
                val delegate = provider.create(env)
                return object : AnalysisCodegenProcessor by delegate {
                    override fun process(context: AnalysisCodegenRoundContext) {
                        val inner = RecordingLogger(context.logger)
                        delegate.process(
                            object : AnalysisCodegenRoundContext by context {
                                override val logger: CodegenLogger = inner
                            },
                        )
                    }
                }
            }

            override fun optionImpact(key: String) = provider.optionImpact(key)
        }

    private inner class RecordingLogger(private val delegate: CodegenLogger) : CodegenLogger {
        private fun record(
            severity: DiagnosticRecord.Severity,
            message: String,
            element: PsiElement?,
        ) {
            synchronized(this@NativeRecorder) { logs += DiagnosticRecord(severity, message, element?.location(), fromProcessor = true) }
        }

        override fun logging(
            message: String,
            element: PsiElement?,
        ) {
            record(DiagnosticRecord.Severity.Logging, message, element)
            delegate.logging(message, element)
        }

        override fun info(
            message: String,
            element: PsiElement?,
        ) {
            record(DiagnosticRecord.Severity.Info, message, element)
            delegate.info(message, element)
        }

        override fun warn(
            message: String,
            element: PsiElement?,
        ) {
            record(DiagnosticRecord.Severity.Warning, message, element)
            delegate.warn(message, element)
        }

        override fun error(
            message: String,
            element: PsiElement?,
        ) {
            record(DiagnosticRecord.Severity.Error, message, element)
            delegate.error(message, element)
        }

        override fun exception(throwable: Throwable) {
            // K の記録（ProcessorRecorder）と同じく、スタックトレースは実行系で変わるので例外の型と文言だけを残す
            record(DiagnosticRecord.Severity.Error, "${throwable::class.java.name}: ${throwable.message}", null)
            delegate.exception(throwable)
        }
    }
}

/** K の記録と同じ `絶対パス:行` の形（正規化が作業ディレクトリを相対にする）。 */
private fun PsiElement.location(): String? {
    val file = containingFile ?: return null
    val path = file.virtualFile?.path ?: file.name
    val text = file.text
    val offset = textOffset.coerceIn(0, text.length)
    val line = text.substring(0, offset).count { it == '\n' } + 1
    return "$path:$line"
}
