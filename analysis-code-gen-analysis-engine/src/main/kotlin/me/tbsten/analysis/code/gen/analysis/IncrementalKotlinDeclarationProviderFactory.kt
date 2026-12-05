/*
 * Copyright Google LLC and the KSP authors
 * （上流のファイルにヘッダが無いため、google/ksp の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/main/kotlin/com/google/devtools/ksp/standalone/IncrementalKotlinDeclarationProviderFactory.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: ktlint で整形。パッケージ名を変更し internal にした。ビルドをまたいで保つための巻き戻し（truncate、ADR-140）と、変更・削除したファイルを以前の provider から外す除外（ADR-143）を足した
package me.tbsten.analysis.code.gen.analysis

import com.intellij.core.CoreApplicationEnvironment
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.analysis.api.KaImplementationDetail
import org.jetbrains.kotlin.analysis.api.KaPlatformInterface
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinCompositeDeclarationProvider
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDeclarationProvider
import org.jetbrains.kotlin.analysis.api.platform.declarations.KotlinDeclarationProviderFactory
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.standalone.base.declarations.KotlinStandaloneDeclarationProviderFactory
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtTypeAlias

@OptIn(KaPlatformInterface::class, KaImplementationDetail::class)
internal class IncrementalKotlinDeclarationProviderFactory(
    private val project: Project,
    private val environment: CoreApplicationEnvironment,
) : KotlinDeclarationProviderFactory {
    /** provider の元になる 1 つの索引と、そのあとで変更・削除されて見せてはいけないファイルのパス（ADR-143）。 */
    private class Entry(
        val factory: KotlinStandaloneDeclarationProviderFactory,
    ) {
        val excludedPaths: MutableSet<String> = HashSet()

        fun scopeFor(scope: GlobalSearchScope): GlobalSearchScope =
            if (excludedPaths.isEmpty()) scope else ExcludingScope(scope, excludedPaths)

        fun isVisible(declaration: com.intellij.psi.PsiElement): Boolean {
            if (excludedPaths.isEmpty()) return true
            val file = declaration.containingFile?.virtualFile ?: return true
            return file.path !in excludedPaths
        }
    }

    private val staticFactories: MutableList<Entry> = mutableListOf()

    override fun createDeclarationProvider(
        scope: GlobalSearchScope,
        contextualModule: KaModule?,
    ): KotlinDeclarationProvider {
        val providers = staticFactories.map { it.factory.createDeclarationProvider(it.scopeFor(scope), contextualModule) }
        return KotlinCompositeDeclarationProvider.create(providers)
    }

    fun update(files: Collection<KtFile>) {
        val skipBuiltIns = staticFactories.isNotEmpty()
        val staticFactory =
            KotlinStandaloneDeclarationProviderFactory(
                project,
                environment,
                files,
                skipBuiltins = skipBuiltIns,
            )
        staticFactories.add(Entry(staticFactory))
    }

    /**
     * いまある provider から [paths] のファイルを見せないようにする（変更・削除したファイルを、環境を作り直さずに外す。ADR-143）。
     * 変更したファイルの新しい中身は、このあとの [update] で別の provider として足す（足した provider は除外されない）。
     */
    fun exclude(paths: Collection<String>) {
        staticFactories.forEach { it.excludedPaths += paths }
    }

    /** いまの provider の数（ラウンドの生成物を巻き戻す基準に使う）。 */
    val size: Int get() = staticFactories.size

    /** [size] 個になるまで、あとから足した provider を捨てる（ビルドをまたいで環境を保つときの巻き戻し。ADR-140）。 */
    fun truncate(size: Int) {
        while (staticFactories.size > size) staticFactories.removeAt(staticFactories.size - 1)
    }

    fun getDirectInheritorCandidates(baseClassName: Name): Set<KtClassOrObject> =
        staticFactories.flatMapTo(mutableSetOf()) { entry ->
            entry.factory.getDirectInheritorCandidates(baseClassName).filter(entry::isVisible)
        }

    fun getInheritableTypeAliases(aliasedName: Name): Set<KtTypeAlias> =
        staticFactories.flatMapTo(mutableSetOf()) { entry ->
            entry.factory.getInheritableTypeAliases(aliasedName).filter(entry::isVisible)
        }
}

/** [excludedPaths] のファイルを見せない scope。provider が持っている間に [excludedPaths] が増えても効く。 */
private class ExcludingScope(
    private val base: GlobalSearchScope,
    private val excludedPaths: Set<String>,
) : GlobalSearchScope(base.project) {
    override fun contains(file: VirtualFile): Boolean = file.path !in excludedPaths && base.contains(file)

    override fun isSearchInModuleContent(aModule: com.intellij.openapi.module.Module): Boolean = base.isSearchInModuleContent(aModule)

    override fun isSearchInLibraries(): Boolean = base.isSearchInLibraries
}
