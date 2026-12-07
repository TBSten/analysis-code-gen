@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package me.tbsten.analysis.code.gen.analysis

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiTreeChangeListener
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.PsiTreeChangeEventImpl
import com.intellij.psi.impl.file.impl.FileManager
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.util.PsiModificationTracker
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * 閉じた解析環境の（または環境から外れた）`KtFile` / `PsiJavaFile` を、使われたとき原因が分かる例外にする（LIF-03、ADR-159）。
 *
 * Processor が `KtFile` を static などに持ち続け、次のビルドで `analyze(oldFile)` に渡すと、AA は最初に `oldFile.project` から
 * `KaSessionProvider` を引く。閉じた環境の project は dispose 済みで、PicoContainer の `IllegalStateException` が
 * （ファイル名の無いメッセージで）出てしまう。ファイルの所属先（`PsiFileImpl.myManager`）を、project がファイル名つきの例外を投げる
 * 「墓標」の PsiManager に付け替えて、`oldFile.project` を通る解析をすべてこの例外にする。
 *
 * - 付け替えるのはファイルの `myManager` だけ。ファイルの本文・名前・パスは読める（読むだけの利用は止めない）
 * - 付け替えた古いファイルは dispose 済みの project・PsiManager への参照も手放す。Processor が持ち続けても環境の残りを道連れにしない
 * - IntelliJ の内部のフィールドに触るので、見つからない版では何もしない（検出が元の例外のままになるだけで、解析結果は変わらない）
 */
internal object StaleFileTombstone {
    /** 付け替えた理由。メッセージに出す。 */
    enum class Reason(
        val text: String,
    ) {
        EnvironmentClosed("その解析環境はもう閉じている（ビルドが終わった）"),
        FileReplaced("そのファイルは解析環境から外れた（書き換え・削除・生成物の巻き戻し）"),
    }

    private val managerField: Field? =
        runCatching { PsiFileImpl::class.java.getDeclaredField("myManager").apply { isAccessible = true } }.getOrNull()

    /** [files] を墓標に付け替える。付け替えられなかったものは、そのままにする。 */
    fun bury(
        files: Collection<PsiFile>,
        reason: Reason,
    ) {
        val field = managerField ?: return
        for (file in files) {
            runCatching {
                if (file !is PsiFileImpl || field.get(file) is TombstonePsiManager) return@runCatching
                val path = file.viewProvider.virtualFile.path
                field.set(file, TombstonePsiManager(tombstoneProject(path, reason), path, reason))
            }
        }
    }

    private fun tombstoneProject(
        path: String,
        reason: Reason,
    ): Project {
        val handler =
            InvocationHandler { proxy, method, args ->
                when (method.name) {
                    "isDisposed" -> true
                    "isOpen", "isInitialized" -> false
                    "getName" -> "tombstone"
                    "toString" -> "Project(tombstone: $path)"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    else -> throw InvalidatedPsiAccessException(path, reason)
                }
            }
        return Proxy.newProxyInstance(Project::class.java.classLoader, arrayOf(Project::class.java), handler) as Project
    }
}

/** 閉じた環境・外れたファイルの PSI を、`analyze` などで使ったときの例外（LIF-03）。 */
internal class InvalidatedPsiAccessException(
    path: String,
    reason: StaleFileTombstone.Reason,
) : IllegalStateException(
        "古い KtFile / PSI `$path` を使った: ${reason.text}。" +
            "KtFile・PSI は、それを渡されたラウンド（ビルド）の中でだけ使える。" +
            "次のビルドでも要る情報は、パスや FQN・KaSymbolPointer のような値で持ち、ビルドごとに取り直す",
    )

/**
 * 墓標の PsiManager。`getProject()` が返す project は、サービスを引こうとすると [InvalidatedPsiAccessException] を投げる。
 * それ以外の操作もすべて同じ例外にする（このファイルはもう環境の一部ではない）。
 */
private class TombstonePsiManager(
    private val project: Project,
    private val path: String,
    private val reason: StaleFileTombstone.Reason,
) : PsiManagerEx() {
    private fun stale(): Nothing = throw InvalidatedPsiAccessException(path, reason)

    override fun getProject(): Project = project

    override fun isDisposed(): Boolean = true

    override fun isBatchFilesProcessingMode(): Boolean = false

    override fun findFile(file: VirtualFile): PsiFile = stale()

    override fun findFile(
        file: VirtualFile,
        context: CodeInsightContext,
    ): PsiFile = stale()

    override fun findViewProvider(file: VirtualFile): FileViewProvider = stale()

    override fun findViewProvider(
        file: VirtualFile,
        context: CodeInsightContext,
    ): FileViewProvider = stale()

    override fun findCachedViewProvider(file: VirtualFile): FileViewProvider? = null

    override fun findDirectory(file: VirtualFile): PsiDirectory = stale()

    override fun areElementsEquivalent(
        element1: PsiElement?,
        element2: PsiElement?,
    ): Boolean = element1 === element2

    override fun reloadFromDisk(file: PsiFile) = stale()

    override fun addPsiTreeChangeListener(listener: PsiTreeChangeListener) = stale()

    override fun addPsiTreeChangeListener(
        listener: PsiTreeChangeListener,
        parentDisposable: Disposable,
    ) = stale()

    override fun removePsiTreeChangeListener(listener: PsiTreeChangeListener) = Unit

    override fun getModificationTracker(): PsiModificationTracker = stale()

    override fun startBatchFilesProcessingMode() = stale()

    override fun finishBatchFilesProcessingMode() = stale()

    override fun <T : Any?> runInBatchFilesMode(computable: Computable<T>): T = stale()

    override fun dropResolveCaches() = Unit

    override fun dropPsiCaches() = Unit

    override fun isInProject(element: PsiElement): Boolean = false

    override fun setAssertOnFileLoadingFilter(
        filter: VirtualFileFilter,
        parentDisposable: Disposable,
    ) = stale()

    override fun isAssertOnFileLoading(file: VirtualFile): Boolean = false

    override fun getFileManager(): FileManager = stale()

    override fun beforeChildAddition(event: PsiTreeChangeEventImpl) = stale()

    override fun beforeChildRemoval(event: PsiTreeChangeEventImpl) = stale()

    override fun beforeChildReplacement(event: PsiTreeChangeEventImpl) = stale()

    override fun beforeChange(isPhysical: Boolean) = stale()

    override fun afterChange(isPhysical: Boolean) = stale()
}
