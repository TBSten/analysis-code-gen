package me.tbsten.analysis.code.gen.port.koin

import me.tbsten.analysis.code.gen.processor.CodeGenerator
import me.tbsten.analysis.code.gen.processor.Dependencies
import java.io.ByteArrayOutputStream
import java.io.OutputStream

// 参考: KSP の CodeGenerator（createNewFile・generatedFile）
//   上流の移植コードは、ファイルを OutputStream に書き足して作る。AA 版の CodeGenerator は中身をまとめて渡す形なので、
//   1 ラウンドぶんの書き込みをここで受け、ラウンドの終わりに [flushTo] でまとめて渡す

/** 1 ラウンドで生成するファイルの書き込み先。 */
internal class KoinOutput {
    private val files = LinkedHashMap<Pair<String, String>, ByteArrayOutputStream>()

    /** KSP の `CodeGenerator.generatedFile`（このラウンドで作ったファイル）。 */
    val generatedFile: List<String> get() = files.keys.map { (packageName, fileName) -> "$packageName/$fileName" }

    /** 上流の `CodeGenerator.getNewFile`。同じファイルをもう一度開くと、上流と同じく中身を作り直す。 */
    fun getNewFile(
        packageName: String = GenerationConfig.getGenerationPath(),
        fileName: String,
    ): OutputStream = ByteArrayOutputStream().also { files[packageName to fileName] = it }

    /** ラウンドの終わりに、書いた中身を渡して空にする。 */
    fun flushTo(codeGenerator: CodeGenerator) {
        files.forEach { (key, stream) ->
            codeGenerator.generateKotlin(key.first, key.second, Dependencies.all, stream.toString(Charsets.UTF_8))
        }
        files.clear()
    }
}
