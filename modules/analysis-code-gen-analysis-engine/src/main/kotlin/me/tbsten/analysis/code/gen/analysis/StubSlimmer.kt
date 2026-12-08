@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.psi.AbstractFileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.stubs.StubBase
import com.intellij.util.io.StringRef
import com.intellij.util.keyFMap.KeyFMap
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtScript
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/**
 * ビルドをまたいで持ち越すソースの PSI（スタブ木）を、使い回しに要らない分だけ小さくする（MEM-03、ADR-148 の続き）。
 *
 * 宣言の索引（`KotlinStandaloneDeclarationProviderFactory`）は、スタブ木を作るとき全スタブの PSI を作らせ、スタブ木のあいだ強く持ち続ける（`StubBase.myPsi`）。
 * 持ち越しの約 25MB のうち、索引が実際に使わないものを外す。外しても PSI が要れば `StubBase.getPsi()` がスタブから作り直す。
 *
 * 1. 宣言（クラス・関数・プロパティ・型エイリアスなど）以外の PSI（型参照・名前参照・修飾子リストなど）への強い参照を外す
 * 2. スタブが持つ名前の文字列（`StringRef`・`String`）を、同じ値のあいだで 1 つにまとめる（`Int`・`String`・`id` のような名前は何千回も出る）
 *
 * いずれも見た目の動作を変えない。1 は PSI の同一性が変わるので、AST を読み込んだファイル（PSI を AST に結び付けて使っている）では行わない。
 * IntelliJ の内部のフィールドに触るので、見つからない版では何もしない。1 つのセッションに 1 つ作る。
 */
internal class StubSlimmer {
    private val done = IdentityHashMap<KtFile, Boolean>()
    private val refs = HashMap<String, StringRef>()
    private val strings = HashMap<String, String>()

    /**
     * [files] を小さくする。PSI はビルドのたびに作り直されるので毎回外し、名前の文字列は最初の 1 度だけまとめる
     * （文字列は作り直されない）。
     */
    fun slim(files: Collection<KtFile>) {
        for (file in files) {
            val first = done.put(file, true) == null
            runCatching { slimFile(file, first) }
        }
    }

    private fun slimFile(
        file: KtFile,
        first: Boolean,
    ) {
        val impl = file as? PsiFileImpl ?: return
        releaseFileState(impl)
        // ⭐️ greenStubTree は木が無いと作り直してしまうので、いまある木だけを見る
        val tree = impl.derefStub() ?: return
        // ⭐️ AST を読み込んだファイルは、スタブの PSI を作り直すと AST に結び付かない（notBoundInExistingAst）ので PSI は外さない
        val clearPsi = impl.treeElement == null
        for (stub in tree.plainList) {
            if (stub !is StubBase<*>) continue
            if (clearPsi) {
                val psi: PsiElement? = stub.cachedPsi
                if (psi != null && psi !is KtNamedDeclaration && psi !is KtClassBody && psi !is KtFile && psi !is KtScript) {
                    myPsiField?.set(stub, null)
                }
            }
            if (first) canonicalizeNames(stub)
        }
    }

    /**
     * ファイルごとの付随物のうち、要れば作り直されるものを手放す（MEM-03、ADR-155）。
     * - `Document`: `AbstractFileViewProvider.myDocument` が `SoftReference` で持つ（System.gc() では消えない）ので参照を消す。仮想ファイルの UserData（HARD_REF_TO_DOCUMENT_KEY）にも強参照があるので外す。要れば本文から作り直される
     * - 仮想ファイルの親の連鎖: `getParent()` が呼ばれるたびにファイルごとに別の連鎖（パスの深さぶん）を遅延生成して持つ。`_parent` を空にすれば要るとき `File` から作り直される
     */
    private fun releaseFileState(impl: PsiFileImpl) {
        runCatching {
            val provider = impl.viewProvider
            val document = viewProviderDocumentField?.get(provider) as? java.lang.ref.Reference<*>
            document?.clear()
        }
        runCatching {
            val virtualFile = impl.viewProvider.virtualFile
            dropDocumentUserData(virtualFile)
            if (virtualFile.javaClass == localVirtualFileClass) localParentField?.set(virtualFile, null)
        }
    }

    /**
     * Document は仮想ファイルの UserData にも強参照がある（約 2KB / ファイル）。キーは版や環境で違うので、値が Document（か、それを指す参照）のものを外す。
     */
    private fun dropDocumentUserData(virtualFile: com.intellij.openapi.vfs.VirtualFile) {
        val map = userMapMethod?.invoke(virtualFile) as? KeyFMap ?: return
        for (key in map.keys) {
            @Suppress("UNCHECKED_CAST")
            val value = map.get(key as Key<Any>)
            val isDocument = value is Document || (value is java.lang.ref.Reference<*> && value.get() is Document)
            if (isDocument) virtualFile.putUserData(key, null)
        }
    }

    private fun canonicalizeNames(stub: StubBase<*>) {
        for (field in nameFields(stub.javaClass)) {
            when (val value = field.get(stub)) {
                is StringRef -> value.string?.let { s -> field.set(stub, refs.getOrPut(s) { value }) }
                is String -> field.set(stub, strings.getOrPut(value) { value })
                is Array<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    val array = value as Array<Any?>
                    for (i in array.indices) {
                        val ref = array[i] as? StringRef ?: continue
                        ref.string?.let { s -> array[i] = refs.getOrPut(s) { ref } }
                    }
                }
            }
        }
    }

    private companion object {
        val myPsiField: Field? = runCatching { StubBase::class.java.getDeclaredField("myPsi").apply { isAccessible = true } }.getOrNull()

        val viewProviderDocumentField: Field? =
            runCatching { AbstractFileViewProvider::class.java.getDeclaredField("myDocument").apply { isAccessible = true } }.getOrNull()

        val userMapMethod: java.lang.reflect.Method? =
            runCatching { UserDataHolderBase::class.java.getDeclaredMethod("getUserMap").apply { isAccessible = true } }.getOrNull()

        /** Kotlin コンパイラの仮想ファイル（`KotlinLocalFileSystem`）。親は `_parent` に遅延で持つ。 */
        val localVirtualFileClass: Class<*>? =
            runCatching { Class.forName("org.jetbrains.kotlin.cli.common.localfs.KotlinLocalVirtualFile") }.getOrNull()
        val localParentField: Field? =
            runCatching { localVirtualFileClass?.getDeclaredField("_parent")?.apply { isAccessible = true } }.getOrNull()

        /** スタブの実装クラスごとの、名前の文字列を持つフィールド（`StringRef`・`StringRef[]`・`String`。最初の StubBase より下だけ）。 */
        val fieldsByClass = HashMap<Class<*>, List<Field>>()

        fun nameFields(type: Class<*>): List<Field> =
            synchronized(fieldsByClass) {
                fieldsByClass.getOrPut(type) {
                    buildList {
                        var c: Class<*>? = type
                        while (c != null && c != StubBase::class.java) {
                            for (f in c.declaredFields) {
                                if (Modifier.isStatic(f.modifiers)) continue
                                val t = f.type
                                if (t == StringRef::class.java || t == String::class.java || t == Array<StringRef>::class.java) {
                                    if (runCatching { f.isAccessible = true }.isSuccess) add(f)
                                }
                            }
                            c = c.superclass
                        }
                    }
                }
            }
    }
}
