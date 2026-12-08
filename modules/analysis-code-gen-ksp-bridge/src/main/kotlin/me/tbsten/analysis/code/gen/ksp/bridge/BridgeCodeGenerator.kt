@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.ksp.bridge

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.intellij.psi.PsiFile
import me.tbsten.analysis.code.gen.engine.spi.DuplicatePolicy
import me.tbsten.analysis.code.gen.engine.spi.OutputKind
import me.tbsten.analysis.code.gen.engine.spi.OutputSink
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin.KSFileImpl
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin.KSFileJavaImpl
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap
import com.google.devtools.ksp.processing.Dependencies as KspDependencies
import me.tbsten.analysis.code.gen.processor.Dependencies as EngineDependencies

/**
 * KSP の [CodeGenerator] を、エンジンの出力トランザクション（[OutputSink]、ADR-014）へ流す（ADR-017、ADR-062）。
 *
 * パスの決め方（拡張子で出力先を選ぶ・パッケージをディレクトリにする）は KSP2 の CodeGeneratorImpl
 * （google/ksp の common-util/src/main/kotlin/com/google/devtools/ksp/common/impl/CodeGeneratorImpl.kt）に合わせて書き直したもの。
 * ファイルへは書かず、stream を閉じたときに内容をまとめて [OutputSink.write] に渡す。
 */
internal class BridgeCodeGenerator : CodeGenerator {
    private var sink: OutputSink? = null

    /** このラウンド（または finish）の頭のソース。 */
    private var files: List<PsiFile> = emptyList()

    /**
     * KSFile のパス → PSI。KSP の Dependencies をエンジンの Dependencies に写すのに使う。
     * ⭐️ KSFile から PSI を直接引けない（[psiOf] の最後の手段）ときだけ、初めて使うときに作る（ラウンドごとに全ファイルのパスを求めない。ADR-145）
     */
    private var filesByPathCache: Map<String, PsiFile>? = null
    private val filesByPath: Map<String, PsiFile>
        get() = filesByPathCache ?: files.associateBy { it.pathKey() }.also { filesByPathCache = it }

    /** このラウンドのソースを同一性で引く集合（[psiOf] で、直接引いた PSI が今のものか確かめる）。 */
    private val currentFiles: Set<PsiFile>
        get() =
            currentFilesCache ?: Collections.newSetFromMap(IdentityHashMap<PsiFile, Boolean>()).also { set ->
                set.addAll(files)
                currentFilesCache = set
            }
    private var currentFilesCache: Set<PsiFile>? = null

    private val opened = hashSetOf<String>()

    /** このラウンドで作ったファイル（パス → 出力先）。KSP2 の generatedFile と同じくラウンドの頭で空にする。 */
    private val openedThisRound = linkedMapOf<String, OutputKind>()

    /** まだ閉じていない stream。Processor が `close()` を忘れても、ラウンドの終わりに書いた分を出力へ渡す（[flushUnclosed]）。 */
    private val unclosed = linkedSetOf<PendingStream>()

    /** このラウンドで [OutputSink.write] に渡した中身（パス → 中身）。同じパスの 2 回目で staging に実体を作るのに使う。 */
    private val writtenThisRound = hashMapOf<String, ByteArray>()

    /** 同じラウンドの 2 回目以降で `FileAlreadyExistsException` を投げたパス。Processor が直接書き直したかを、ラウンドの終わりに見る。 */
    private val rewritable = linkedMapOf<String, OutputKind>()

    val knownFiles: List<PsiFile> get() = filesByPath.values.toList()

    /** ラウンド（または finish）の頭で、今の出力口と、その時点のソースを受け取る。 */
    fun begin(
        output: OutputSink,
        files: List<PsiFile>,
    ) {
        sink = output
        this.files = files
        filesByPathCache = null
        currentFilesCache = null
        openedThisRound.clear()
        writtenThisRound.clear()
        rewritable.clear()
    }

    /**
     * KSP2 の CodeGeneratorImpl と同じく、このラウンドで作ったファイルの絶対パス（ラウンドをまたいで溜めない）。
     * Koin などは「このラウンドで何か作ったか」の判定に使う（ADR-069）。
     * KSP2 の CodeGenerator は全 Processor で 1 つなので、先に走った Processor が作ったファイルも含める（ADR-125）。
     * 自分がまだ閉じていない stream のファイル（[openedThisRound]）と、エンジンに渡し済みのファイル（全 Processor 分）の和
     */
    override val generatedFile: Collection<File>
        get() {
            val output = sink ?: return emptyList()
            val own = openedThisRound.map { (path, kind) -> output.stagingFile(kind, path) }
            return (own + output.stagedFiles()).distinct()
        }

    override fun createNewFile(
        dependencies: KspDependencies,
        packageName: String,
        fileName: String,
        extensionName: String,
    ): OutputStream = open(dependencies, pathOf(packageName, fileName, extensionName), extensionName)

    override fun createNewFileByPath(
        dependencies: KspDependencies,
        path: String,
        extensionName: String,
    ): OutputStream = open(dependencies, withExtension(path, extensionName), extensionName)

    override fun associate(
        sources: List<KSFile>,
        packageName: String,
        fileName: String,
        extensionName: String,
    ) = associateByPathInternal(sources, pathOf(packageName, fileName, extensionName), extensionName)

    override fun associateByPath(
        sources: List<KSFile>,
        path: String,
        extensionName: String,
    ) = associateByPathInternal(sources, withExtension(path, extensionName), extensionName)

    override fun associateWithClasses(
        classes: List<KSClassDeclaration>,
        packageName: String,
        fileName: String,
        extensionName: String,
    ) = associate(classes.mapNotNull { it.containingFile }, packageName, fileName, extensionName)

    override fun associateWithFunctions(
        functions: List<KSFunctionDeclaration>,
        packageName: String,
        fileName: String,
        extensionName: String,
    ) = associate(functions.mapNotNull { it.containingFile }, packageName, fileName, extensionName)

    override fun associateWithProperties(
        properties: List<KSPropertyDeclaration>,
        packageName: String,
        fileName: String,
        extensionName: String,
    ) = associate(properties.mapNotNull { it.containingFile }, packageName, fileName, extensionName)

    private fun open(
        dependencies: KspDependencies,
        path: String,
        extensionName: String,
    ): OutputStream {
        val output = checkNotNull(sink) { "KSP の CodeGenerator はラウンドの外では使えません" }
        val kind = kindOf(extensionName)
        // KSP2 と同じく、作った時点で重複を検出する（ラウンドをまたいでも同じ。ADR-017・TRM-04）。例外の file は
        // KSP2 と同じく実在する出力の絶対パスにする。Koin などは例外を捕まえてその file に直接書き直す（ADR-069）
        if (!opened.add(path)) {
            // 先に開いた stream を閉じていないと、例外の file（staging）がまだ無く、直接書き直す側が書き足せない（ADR-099）。
            // 閉じて staging に書いてから例外にする。親ディレクトリも念のため作る（KSP2 は 1 回目の時点で作っている）
            unclosed.filter { it.path == path }.forEach { it.close() }
            val existing = output.stagingFile(kind, path)
            existing.parentFile?.mkdirs()
            // 同じラウンドで作ったパスは staging にまだ実体が無い（Round Commit で置かれる）。KSP2 は 1 回目の時点で実体があるので、
            // 直接書き直す側（Koin）が書いた内容が最終になる。実体を置き、ラウンドの終わりに書き直された内容を取り込む（ADR-108）
            val written = writtenThisRound[path]
            if (written != null) {
                // 1 回目の重複でだけ実体を（前の実行の残りがあっても）このラウンドの中身にそろえる。2 回目以降は直接書いた内容を残す
                if (path !in rewritable) existing.writeBytes(written)
                rewritable[path] = kind
            }
            throw FileAlreadyExistsException(existing)
        }
        openedThisRound[path] = kind
        val engineDependencies = dependencies.toEngine()
        return PendingStream(output, kind, path, engineDependencies).also { unclosed += it }
    }

    /**
     * 閉じ忘れの stream を、書いた分だけ出力へ渡す。KSP2 は stream へ書いた内容がそのままファイルに残るので、
     * Processor が `close()` を呼ばなくても生成物は消えない（Koin Annotations の `@KoinApplication` が閉じずに終わる。XD-04）。
     * ラウンドの終わりと finish の終わりに呼ぶ。渡したあとの `close()` は何もしない。
     */
    fun flushUnclosed() {
        unclosed.toList().forEach { it.close() }
        adoptRewrites()
    }

    /**
     * 同じパスを 2 回作って `FileAlreadyExistsException.file` へ直接書き直された内容を、そのパスの出力の中身にする（ADR-108）。
     * KSP2 は最後に書いた内容がファイルに残る。Round Commit は [OutputSink.write] に渡した中身で staging を上書きするので、
     * 先に差し替えておかないと書き直しが消える。
     */
    private fun adoptRewrites() {
        val output = sink ?: return
        for ((path, kind) in rewritable) {
            val file = output.stagingFile(kind, path)
            if (!file.isFile) continue
            val content = file.readBytes()
            if (!content.contentEquals(writtenThisRound[path])) output.replace(kind, path, content)
        }
        rewritable.clear()
    }

    private inner class PendingStream(
        private val output: OutputSink,
        private val kind: OutputKind,
        val path: String,
        private val dependencies: EngineDependencies,
    ) : ByteArrayOutputStream() {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            unclosed -= this
            super.close()
            // 同じパスへの 2 回目は KSP と同じ FileAlreadyExistsException（ADR-017・TRM-04）
            val content = toByteArray()
            output.write(kind, path, content, dependencies, DuplicatePolicy.ThrowKspException)
            writtenThisRound[path] = content
        }
    }

    private fun associateByPathInternal(
        sources: List<KSFile>,
        path: String,
        extensionName: String,
    ) {
        val output = checkNotNull(sink) { "KSP の CodeGenerator はラウンドの外では使えません" }
        output.associate(kindOf(extensionName), path, EngineDependencies.isolating(sources.mapNotNull(::psiOf)))
    }

    private fun KspDependencies.toEngine(): EngineDependencies {
        if (isAllSources) return EngineDependencies.all
        val files = originatingFiles.mapNotNull(::psiOf)
        return if (aggregating) EngineDependencies.aggregating(files) else EngineDependencies.isolating(files)
    }

    /**
     * KSFile から PSI を引く。
     * ⭐️ 直接引けた PSI は、このラウンドのソースに入っているときだけ使う（前のラウンドの KSFile は、値が無効か、古い PSI を指すため）
     */
    private fun psiOf(file: KSFile): PsiFile? {
        val direct =
            when (file) {
                is KSFileImpl -> runCatching { file.ktFileSymbol.psi as? PsiFile }.getOrNull()
                is KSFileJavaImpl -> file.psi
                else -> null
            }
        if (direct != null && direct in currentFiles) return direct
        return filesByPath[file.filePath]
    }

    private companion object {
        fun pathOf(
            packageName: String,
            fileName: String,
            extensionName: String,
        ): String {
            val packageDirs = if (packageName != "") packageName.split(".").joinToString("/") + "/" else ""
            return withExtension(packageDirs + fileName, extensionName)
        }

        fun withExtension(
            path: String,
            extensionName: String,
        ): String = if (extensionName != "") "$path.$extensionName" else path

        // KSP は class を classes ディレクトリへ書くが、エンジンに対応する出力先が無いのでリソースとして扱う（ADR-062）
        fun kindOf(extensionName: String): OutputKind =
            when (extensionName) {
                "kt" -> OutputKind.Kotlin
                "java" -> OutputKind.Java
                else -> OutputKind.Resource
            }
    }
}

/** KSFile.filePath と突き合わせるためのキー（KSP2 の KSFile.filePath は VirtualFile のパス）。 */
internal fun PsiFile.pathKey(): String = virtualFile?.path ?: name
