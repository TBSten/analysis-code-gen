@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.fileEditor.impl.FileDocumentManagerBase
import com.intellij.psi.AbstractFileViewProvider
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.stubs.StubBase
import com.intellij.util.io.StringRef
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtScript
import java.lang.ref.Reference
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
 * 3. 要るときに作り直される `Document`（ソースの文章の写し）を手放す
 *
 * いずれも見た目の動作を変えない（1 は PSI の同一性だけ変わるが、巻き戻し・更新のあとは前の PSI を誰も持たない）。
 * IntelliJ の内部のフィールドに触るので、見つからない版では何もしない。1 つのセッションに 1 つ作り、ファイルごとに 1 度だけ処理する。
 */
internal class StubSlimmer {
    private val done = IdentityHashMap<KtFile, Boolean>()
    private val refs = HashMap<String, StringRef>()
    private val strings = HashMap<String, String>()

    /**
     * [files] を小さくする。PSI と `Document` はビルドのたびに作り直されるので毎回外し、名前の文字列は最初の 1 度だけまとめる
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
        (file.viewProvider as? AbstractFileViewProvider)?.let { provider ->
            documentField?.let { (it.get(provider) as? Reference<*>)?.clear() }
        }
        // ⭐️ Document は VirtualFile の UserData にも強く持たれる（FileDocumentManager が登録する）。要るときは作り直される
        file.virtualFile?.putUserData(FileDocumentManagerBase.HARD_REF_TO_DOCUMENT_KEY, null)
        val tree = (file as? PsiFileImpl)?.greenStubTree ?: return
        for (stub in tree.plainList) {
            if (stub !is StubBase<*>) continue
            val psi: PsiElement? = stub.cachedPsi
            if (psi != null && psi !is KtNamedDeclaration && psi !is KtClassBody && psi !is KtFile && psi !is KtScript) {
                myPsiField?.set(stub, null)
            }
            if (first) canonicalizeNames(stub)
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
        val documentField: Field? =
            runCatching { AbstractFileViewProvider::class.java.getDeclaredField("myDocument").apply { isAccessible = true } }.getOrNull()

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
