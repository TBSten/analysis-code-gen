@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.engine

import com.intellij.psi.PsiElement
import me.tbsten.analysis.code.gen.analysis.AnalysisEnvironment
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * 生成したファイルの宣言が、既存のソースの宣言と同じ FQN で衝突していないかを Validate の段で調べる（TRM-07、RND-05、ADR-014・081）。
 *
 * コンパイルまで進めると「Redeclaration」というコンパイラのエラーになり、どの Processor が原因か分からない。
 * 解析に入れる前に止めて、Processor 名と既存ファイルの場所付きの診断にする。
 * 対象は class / object / interface / typealias。関数・プロパティはオーバーロードがあるので見ない。
 */
internal class DeclarationConflicts(
    private val env: AnalysisEnvironment,
    private val diagnostics: DiagnosticCollector,
) {
    /**
     * 解析環境にあるファイルの宣言（FQN → 宣言）。ラウンドをまたいで持ち、増えたファイルの分だけ足す（ADR-145）。
     * 生成物の宣言は入れない（次のラウンドでは、解析環境のファイルとして入ってくるため。入れると同じ宣言が 2 つになって衝突に見える）。
     */
    private val known = linkedMapOf<String, MutableList<KtDeclaration>>()

    /** [known] に入れた解析環境のファイル（PSI の同一性で引く）。 */
    private val indexed = java.util.IdentityHashMap<KtFile, Boolean>()

    /** [existing]（解析環境にあるファイル）に対して [entries] の衝突を調べ、error を出す。1 つでも衝突したら true。 */
    fun report(
        existing: List<KtFile>,
        entries: List<OutputTransaction.Entry>,
    ): Boolean {
        if (entries.isEmpty()) return false
        // ⭐️ 全ファイルの宣言を毎回作り直さない。ファイルが消えた・PSI が置き換わったとき（環境の作り直し）だけ、最初から作り直す
        if (existing.count { indexed.containsKey(it) } != indexed.size) {
            known.clear()
            indexed.clear()
        }
        existing.forEach { file ->
            if (indexed.put(file, true) == null) {
                file.typeLikeDeclarations().forEach { (fqName, d) -> known.getOrPut(fqName) { mutableListOf() } += d }
            }
        }
        // この呼び出しで見つけた生成物の宣言（同じ呼び出しの中の別の生成物との衝突を見る）
        val generated = linkedMapOf<String, MutableList<KtDeclaration>>()
        var conflict = false
        val psiFactory = KtPsiFactory(env.project, markGenerated = false)
        for (entry in entries) {
            val file = psiFactory.createFile(entry.relativePath.substringAfterLast('/'), entry.content.toString(Charsets.UTF_8))
            for ((fqName, declaration) in file.typeLikeDeclarations()) {
                val clash =
                    (known[fqName].orEmpty() + generated[fqName].orEmpty()).firstOrNull { !it.isExpectActualPair(declaration) }
                if (clash != null) {
                    conflict = true
                    // 生成物の 1 行目（多くの Processor は自分の名前を書く）も出す。Processor 名だけでは、どの生成かが分からないことがある
                    val head =
                        file.text
                            .lineSequence()
                            .firstOrNull { it.isNotBlank() }
                            ?.trim()
                            ?.take(120)
                            .orEmpty()
                    diagnostics.report(
                        Diagnostic.Severity.Error,
                        "生成した宣言 $fqName（${entry.key}、ラウンド ${entry.round}、1 行目: $head）が、" +
                            "既存の宣言と同じ FQN で衝突する: ${clash.containingFile.name}",
                        entry.processorName,
                        clash as PsiElement,
                    )
                } else {
                    generated.getOrPut(fqName) { mutableListOf() } += declaration
                }
            }
        }
        return conflict
    }

    /**
     * ファイルの class / object / interface / typealias（local は除く）と、その FQN。
     *
     * ⭐️ `declarations` をたどる（stub があればソースの本文を parse しない）。全 PSI をたどる `collectDescendantsOfType` は、関数の本文まで
     * 全ファイルを毎ラウンド parse してしまい、ファイル数に比例して遅かった（ACG-86）。local の宣言は本文の中にしか無いので、たどらなくても同じ結果になる。
     */
    private fun KtFile.typeLikeDeclarations(): List<Pair<String, KtDeclaration>> {
        // script は宣言が script の本文に入るので、全 PSI をたどる従来の方法に任せる
        // isScript() は parse しないと分からない（全ファイルを parse してしまう）ので、拡張子で見る
        if (name.endsWith(".kts")) return scriptTypeLikeDeclarations()
        val result = ArrayList<Pair<String, KtDeclaration>>()

        fun visit(declaration: KtDeclaration) {
            when (declaration) {
                is KtClassOrObject -> {
                    if (declaration.name != null) declaration.fqName?.asString()?.let { result += it to declaration }
                    declaration.declarations.forEach(::visit)
                }
                is KtTypeAlias -> declaration.fqName?.asString()?.let { result += it to declaration }
                else -> Unit
            }
        }
        declarations.forEach(::visit)
        return result
    }

    private fun KtFile.scriptTypeLikeDeclarations(): List<Pair<String, KtDeclaration>> =
        collectDescendantsOfType<KtDeclaration>()
            .filter { (it is KtClassOrObject && !it.isLocal() && it.name != null) || it is KtTypeAlias }
            .mapNotNull { d ->
                val fqName =
                    when (d) {
                        is KtClassOrObject -> d.fqName
                        is KtTypeAlias -> d.fqName
                        else -> null
                    }
                fqName?.asString()?.let { it to d }
            }

    /** expect と actual は同じ FQN で正しく並ぶ。 */
    private fun KtDeclaration.isExpectActualPair(other: KtDeclaration): Boolean =
        (hasModifier(KtTokens.EXPECT_KEYWORD) && other.hasModifier(KtTokens.ACTUAL_KEYWORD)) ||
            (hasModifier(KtTokens.ACTUAL_KEYWORD) && other.hasModifier(KtTokens.EXPECT_KEYWORD))
}
