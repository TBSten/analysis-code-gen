@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.tbsten.analysis.code.gen.engine.AnalysisCodegenEngine
import me.tbsten.analysis.code.gen.engine.Diagnostic
import me.tbsten.analysis.code.gen.engine.EngineRequest
import me.tbsten.analysis.code.gen.engine.EngineResult
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.File
import java.io.PrintStream

/** CLI の本体。標準出力・標準エラーを引数で受けるので、1 回の呼び出しが 1 つの終了コードに対応する（ADR-040）。 */
internal class CliApp(
    private val out: PrintStream,
    private val err: PrintStream,
) {
    /** 入力の誤り。終了コード 2 で、[message] が標準エラーの 1 行目になる。 */
    private class InputError(message: String, val showUsage: Boolean = false) : Exception(message)

    private enum class Format { Text, Json }

    private class Options(
        val model: File,
        val units: List<String>,
        val forceFull: Boolean,
        val format: Format,
    )

    fun run(args: List<String>): Int =
        try {
            val options = parse(args)
            val model = readModel(options.model)
            val units = selectUnits(model, options.units)
            units.forEach { checkProcessors(model, it) }
            generate(model, units, options)
        } catch (e: InputError) {
            err.println(e.message)
            if (e.showUsage) err.println(USAGE)
            EXIT_INPUT_ERROR
        } catch (e: Throwable) {
            err.println("analysisCodeGen: 想定外のエラー: ${e.stackTraceToString().trimEnd()}")
            EXIT_INTERNAL_ERROR
        }

    // --- 引数 ---

    private fun parse(args: List<String>): Options {
        if (args.firstOrNull() != COMMAND) {
            throw InputError("コマンドが無い、または不明: ${args.firstOrNull() ?: "(なし)"}", showUsage = true)
        }
        var model: String? = null
        val units = mutableListOf<String>()
        var forceFull = false
        var format = Format.Text
        val rest = args.drop(1).iterator()

        fun value(flag: String): String = if (rest.hasNext()) rest.next() else throw InputError("$flag に値が要る", showUsage = true)
        while (rest.hasNext()) {
            when (val flag = rest.next()) {
                "--model" -> model = value(flag)
                "--unit" -> units += value(flag)
                "--force-full" -> forceFull = true
                "--format" ->
                    format =
                        when (val v = value(flag)) {
                            "text" -> Format.Text
                            "json" -> Format.Json
                            else -> throw InputError("--format は text か json: $v", showUsage = true)
                        }
                else -> throw InputError("不明な引数: $flag", showUsage = true)
            }
        }
        return Options(
            model = File(model ?: throw InputError("--model が要る（project-model.json のパス）", showUsage = true)),
            units = units,
            forceFull = forceFull,
            format = format,
        )
    }

    // --- 入力の検査 ---

    private fun readModel(file: File): ProjectModel {
        if (!file.isFile) throw InputError("モデルが読めない: ${file.absolutePath}")
        val root =
            try {
                MODEL_JSON.parseToJsonElement(file.readText()).jsonObject
            } catch (e: Exception) {
                throw InputError("モデルが JSON として不正: ${file.absolutePath}（${e.message?.lineSequence()?.firstOrNull()}）")
            }
        // 形が変わった将来の版は、デコードの前に版で弾く（読めずに落ちると原因が分からない）
        val version = root["schemaVersion"]?.jsonPrimitive?.intOrNull
        if (version != ProjectModel.SCHEMA_VERSION) {
            throw InputError(
                "対応しない schemaVersion: $version（${file.absolutePath}）。この CLI が読める schemaVersion は ${ProjectModel.SCHEMA_VERSION}",
            )
        }
        return try {
            MODEL_JSON.decodeFromJsonElement(ProjectModel.serializer(), root)
        } catch (e: Exception) {
            throw InputError("モデルの形が不正: ${file.absolutePath}（${e.message?.lineSequence()?.firstOrNull()}）")
        }
    }

    private fun selectUnits(
        model: ProjectModel,
        requested: List<String>,
    ): List<String> {
        val known = model.units.map { it.name }
        requested.firstOrNull { it !in known }?.let { missing ->
            throw InputError("実行単位 $missing がモデルに無い。ある単位: ${known.joinToString(", ")}")
        }
        return requested.ifEmpty { known }.distinct()
    }

    private fun checkProcessors(
        model: ProjectModel,
        unitName: String,
    ) {
        val unit = model.units.single { it.name == unitName }
        for (processor in unit.processors) {
            for (path in processor.classpath) {
                val file = File(path).let { if (it.isAbsolute) it else File(model.rootDir).resolve(path) }
                if (!file.exists()) throw InputError("Processor の classpath のファイルが無い: ${file.path}（実行単位 $unitName、${processor.component}）")
            }
        }
    }

    // --- 生成 ---

    private fun generate(
        model: ProjectModel,
        units: List<String>,
        options: Options,
    ): Int {
        val engine = AnalysisCodegenEngine()
        val results = units.map { it to engine.run(EngineRequest(model = model, unitName = it, forceFull = options.forceFull)) }
        when (options.format) {
            Format.Text -> printText(results)
            Format.Json -> out.println(MODEL_JSON.encodeToString(JsonObject.serializer(), toJson(results)))
        }
        return if (results.all { it.second.success }) EXIT_SUCCESS else EXIT_GENERATION_FAILED
    }

    /** 診断は標準エラーに 1 行 1 件、最後に標準出力へ集計 1 行（ADR-040）。 */
    private fun printText(results: List<Pair<String, EngineResult>>) {
        results.forEach { (unit, result) -> result.diagnostics.forEach { err.println(render(unit, it)) } }
        val all = results.flatMap { it.second.diagnostics }
        out.println(
            "analysisCodeGen: ${results.count { it.second.success }}/${results.size} units, " +
                "${results.sumOf { it.second.generatedFiles.size }} files, " +
                "${all.count { it.severity == Diagnostic.Severity.Error }} errors, " +
                "${all.count { it.severity == Diagnostic.Severity.Warning }} warnings",
        )
    }

    /** `<severity>: [<unit>][<processor>] <file>:<line>: <message>`。Processor・ファイル・行が無ければ省く。 */
    private fun render(
        unit: String,
        d: Diagnostic,
    ): String =
        buildString {
            append(d.severity.name.lowercase()).append(": [").append(unit).append("]")
            d.processorName?.let { append("[").append(it).append("]") }
            append(' ')
            if (d.file != null) {
                append(d.file)
                d.line?.let { append(":").append(it) }
                append(": ")
            }
            append(d.message)
        }

    private fun toJson(results: List<Pair<String, EngineResult>>): JsonObject =
        buildJsonObject {
            put("success", JsonPrimitive(results.all { it.second.success }))
            put(
                "units",
                JsonArray(
                    results.map { (name, r) ->
                        buildJsonObject {
                            put("name", JsonPrimitive(name))
                            put("success", JsonPrimitive(r.success))
                            put("rounds", JsonPrimitive(r.rounds))
                            put("generatedFiles", JsonArray(r.generatedFiles.map(::JsonPrimitive)))
                            put(
                                "diagnostics",
                                JsonArray(
                                    r.diagnostics.map { d ->
                                        buildJsonObject {
                                            put("severity", JsonPrimitive(d.severity.name.lowercase()))
                                            put("message", JsonPrimitive(d.message))
                                            put("processor", d.processorName?.let(::JsonPrimitive) ?: JsonNull)
                                            put("file", d.file?.let(::JsonPrimitive) ?: JsonNull)
                                            put("line", d.line?.let(::JsonPrimitive) ?: JsonNull)
                                        }
                                    },
                                ),
                            )
                        }
                    },
                ),
            )
        }

    private companion object {
        const val COMMAND = "generate"
        const val EXIT_SUCCESS = 0
        const val EXIT_GENERATION_FAILED = 1
        const val EXIT_INPUT_ERROR = 2
        const val EXIT_INTERNAL_ERROR = 3
        const val USAGE =
            "Usage: analysis-codegen generate --model <project-model.json> [--unit <name>]... [--force-full] [--format text|json]"
        val MODEL_JSON = Json { ignoreUnknownKeys = true }
    }
}
