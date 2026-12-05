package me.tbsten.analysis.code.gen.ksp.bridge

import com.google.devtools.ksp.symbol.KSFile
import com.intellij.psi.PsiFile

/**
 * ラウンドで Processor に見せるファイルの一覧（[KSFile] のリスト）。使われるまで [KSFile] を作らない（ADR-145）。
 *
 * KSFile の作成は AA のファイルのシンボル（FIR の構築）を伴い、1,000 ファイルで数十 ms かかる。ラウンドごとに全ファイルぶんを作っても、
 * `getAllFiles` を呼ばない Processor や、注釈の書かれていないファイルでは使われない。要素を取り出したとき（`get`）に初めて作る。
 * 作ったものは同じ一覧の中で覚える（同じ KSFile が返る）。
 *
 * 注釈を探す走査（`getSymbolsWithAnnotation`）は、[mayHaveAnnotationsAt] が false のファイルを KSFile を作らずに飛ばす。
 */
internal class BridgeLazyKSFileList(
    private val sources: List<Source>,
) : AbstractList<KSFile>(),
    RandomAccess {
    /** 一覧の 1 要素の元になるファイル（[psi]）と、KSFile の作り方。 */
    class Source(
        val psi: PsiFile,
        val create: () -> KSFile,
    )

    private val created = arrayOfNulls<KSFile>(sources.size)

    override val size: Int get() = sources.size

    override fun get(index: Int): KSFile = created[index] ?: sources[index].create().also { created[index] = it }

    /** [index] 番目のファイル名。KSFile を作らずに分かる。 */
    fun fileNameAt(index: Int): String = sources[index].psi.name

    /**
     * [index] 番目のファイルに、注釈が 1 つでもありうるか。
     *
     * Kotlin も Java も、注釈は必ず `@` で書く。ソースに `@` が 1 文字も無ければ、注釈付きの宣言（ファイルの注釈を含む）は無い。
     * `@` があっても、コメント・文字列・ラベル（`return@f`・`this@A`）かもしれない。その場合は true を返し、いつもどおり走査する（取りこぼさない側に倒す）。
     */
    fun mayHaveAnnotationsAt(index: Int): Boolean = containsAtSign(sources[index].psi.viewProvider.contents)

    private fun containsAtSign(text: CharSequence): Boolean {
        for (i in 0 until text.length) if (text[i] == '@') return true
        return false
    }
}
