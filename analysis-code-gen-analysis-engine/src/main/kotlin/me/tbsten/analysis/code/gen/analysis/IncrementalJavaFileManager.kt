/*
 * Copyright Google LLC and the KSP authors
 * （上流のファイルにヘッダが無いため、google/ksp の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/main/kotlin/com/google/devtools/ksp/standalone/IncrementalJavaFileManager.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: ktlint で整形。パッケージ名を変更し internal にした。ビルドをまたいで環境を保つため、足した Java の索引を戻す reset() と、root の重複登録を避ける registeredRoots を追加した（ADR-151）
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package me.tbsten.analysis.code.gen.analysis

import com.intellij.core.CorePackageIndex
import com.intellij.openapi.roots.PackageIndex
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.impl.file.impl.JavaFileManager
import com.intellij.psi.search.ProjectScope
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.standalone.base.declarations.KotlinStandaloneJvmDependenciesIndex
import org.jetbrains.kotlin.analysis.api.standalone.base.projectStructure.StandaloneProjectFactory
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.cli.jvm.compiler.JvmPackagePartProvider
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCliJavaFileManagerImpl
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreProjectEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.computeDefaultRootModules
import org.jetbrains.kotlin.cli.jvm.compiler.getJavaModuleRoots
import org.jetbrains.kotlin.cli.jvm.index.JavaRoot
import org.jetbrains.kotlin.cli.jvm.index.JvmDependenciesDynamicCompoundIndex
import org.jetbrains.kotlin.cli.jvm.index.SingleJavaFileRootsIndex
import org.jetbrains.kotlin.cli.jvm.modules.CliJavaModuleFinder
import org.jetbrains.kotlin.cli.jvm.modules.JavaModuleGraph
import org.jetbrains.kotlin.config.ApiVersion
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.LanguageVersion
import org.jetbrains.kotlin.config.LanguageVersionSettingsImpl

internal class IncrementalJavaFileManager(
    val environment: KotlinCoreProjectEnvironment,
    val rootsIndex: JvmDependenciesDynamicCompoundIndex,
) {
    lateinit var packagePartProviders: List<JvmPackagePartProvider>
    val singleJavaFileRoots = mutableListOf<JavaRoot>()

    /** [initialize] の直後の状態（[reset] で戻す先）。 */
    private var baseIndexCount = 0
    private var baseSingleJavaFileRoots = 0

    /** すでに Java のクラスパスに足した root。同じ root を毎ビルド足し直して増えないようにする（[reset] で戻しても root 自体は残す）。 */
    private val registeredRoots = HashSet<com.intellij.openapi.vfs.VirtualFile>()

    fun initialize(
        modules: List<KaModule>,
        sourceFiles: Set<PsiJavaFile>,
    ) {
        val project = environment.project
        val javaFileManager = project.getService(JavaFileManager::class.java) as KotlinCliJavaFileManagerImpl
        val compilerConfiguration = CompilerConfiguration.create()
        val javaModuleFinder = CliJavaModuleFinder(null, compilerConfiguration, javaFileManager, project, null)
        val javaModuleGraph = JavaModuleGraph(javaModuleFinder)
        // StandaloneProjectFactory.findJvmRootsForJavaFiles resolves the package root directories
        // for each PsiJavaFile (e.g., `/src/main/java` for `package com.example;` in
        // `/src/main/java/com/example/Foo.java`) so that JvmDependenciesIndex, JavaFileManager,
        // and PackageIndex can resolve Java packages and package-info.java annotations for source
        // files.
        val allSourceFileRoots =
            StandaloneProjectFactory.findJvmRootsForJavaFiles(sourceFiles.toList()).map {
                JavaRoot(it.virtualFile, JavaRoot.RootType.SOURCE)
            }
        val jdkRoots = getDefaultJdkModuleRoots(javaModuleFinder, javaModuleGraph)
        val libraryRoots = StandaloneProjectFactory.getAllBinaryRoots(modules, environment.environment)

        val roots =
            buildList {
                addAll(libraryRoots)
                addAll(allSourceFileRoots)
                addAll(jdkRoots)
            }

        singleJavaFileRoots.addAll(
            sourceFiles.map { JavaRoot(it.virtualFile, JavaRoot.RootType.SOURCE) },
        )

        rootsIndex.apply {
            addIndex(KotlinStandaloneJvmDependenciesIndex(roots))
        }

        val corePackageIndex = project.getService(PackageIndex::class.java) as CorePackageIndex
        roots.forEach { javaRoot ->
            if (javaRoot.file.isDirectory) {
                if (javaRoot.type == JavaRoot.RootType.SOURCE) {
                    // NB: [JavaCoreProjectEnvironment#addSourcesToClasspath] calls:
                    //   1) [CoreJavaFileManager#addToClasspath], which is used to look up Java roots;
                    //   2) [CorePackageIndex#addToClasspath], which populates [PackageIndex]; and
                    //   3) [FileIndexFacade#addLibraryRoot], which conflicts with this SOURCE root when generating a library scope.
                    // Thus, here we manually call first two, which are used to:
                    //   1) create [PsiPackage] as a package resolution result; and
                    //   2) find directories by package name.
                    // With both supports, annotations defined in package-info.java can be properly propagated.
                    if (registeredRoots.add(javaRoot.file)) {
                        javaFileManager.addToClasspath(javaRoot.file)
                        corePackageIndex.addToClasspath(javaRoot.file)
                    }
                } else {
                    environment.addSourcesToClasspath(javaRoot.file)
                }
            }
        }

        packagePartProviders =
            listOf(
                StandaloneProjectFactory
                    .createPackagePartsProvider(
                        libraryRoots + jdkRoots,
                        LanguageVersionSettingsImpl(LanguageVersion.LATEST_STABLE, ApiVersion.LATEST),
                    ).invoke(ProjectScope.getLibrariesScope(project)),
            )

        javaFileManager.initialize(
            rootsIndex,
            packagePartProviders,
            SingleJavaFileRootsIndex(singleJavaFileRoots),
            true,
            null,
        )
        baseIndexCount = indicesOf(rootsIndex)?.size ?: 0
        baseSingleJavaFileRoots = singleJavaFileRoots.size
    }

    /**
     * [add] で足した Java の生成物の索引を外し、[initialize] の直後の状態に戻す（ビルドをまたいで環境を保つとき。ADR-140・151）。
     *
     * 足すのは次の 3 つで、いまの root 索引の末尾・単独ファイルの root・クラス名のキャッシュを戻す。
     * クラスパスに足した root（生成物の Java の置き場）は残す。ディレクトリの中身はその都度ファイルシステムから読むので、
     * 次のビルドで中身が違っても（無くなっても）古い結果は返さない。
     * 戻せなかった（Kotlin の版で内部の形が違う）ときは false を返し、呼び出し側がセッションを閉じる。
     */
    fun reset(): Boolean {
        val indices = indicesOf(rootsIndex) ?: return false
        if (indices.size < baseIndexCount) return false
        val project = environment.project
        val javaFileManager = project.getService(JavaFileManager::class.java) as KotlinCliJavaFileManagerImpl
        return try {
            while (indices.size > baseIndexCount) indices.removeAt(indices.size - 1)
            while (singleJavaFileRoots.size > baseSingleJavaFileRoots) singleJavaFileRoots.removeAt(singleJavaFileRoots.size - 1)
            javaFileManager.initialize(
                rootsIndex,
                packagePartProviders,
                SingleJavaFileRootsIndex(singleJavaFileRoots),
                true,
                null,
            )
            // 前のビルドの Java のクラスを覚えたままにしない（生成物の Java が次のビルドでは無いこともある）
            for (name in listOf("topLevelClassesCache", "binaryCache")) {
                val field = KotlinCliJavaFileManagerImpl::class.java.getDeclaredField(name).apply { isAccessible = true }
                (field.get(javaFileManager) as MutableMap<*, *>).clear()
            }
            true
        } catch (_: ReflectiveOperationException) {
            false
        } catch (_: ClassCastException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    fun add(sourceFiles: Set<PsiJavaFile>) {
        val project = environment.project
        val javaFileManager = project.getService(JavaFileManager::class.java) as KotlinCliJavaFileManagerImpl
        // StandaloneProjectFactory.findJvmRootsForJavaFiles resolves the package root directories
        // for each PsiJavaFile (e.g., `/src/main/java` for `package com.example;` in
        // `/src/main/java/com/example/Foo.java`) so that JvmDependenciesIndex, JavaFileManager,
        // and PackageIndex can resolve Java packages and package-info.java annotations for source
        // files.
        val roots =
            StandaloneProjectFactory.findJvmRootsForJavaFiles(sourceFiles.toList()).map {
                JavaRoot(it.virtualFile, JavaRoot.RootType.SOURCE)
            }

        singleJavaFileRoots.addAll(
            sourceFiles.map { JavaRoot(it.virtualFile, JavaRoot.RootType.SOURCE) },
        )

        rootsIndex.apply {
            addIndex(KotlinStandaloneJvmDependenciesIndex(roots))
        }

        val corePackageIndex = project.getService(PackageIndex::class.java) as CorePackageIndex
        roots.forEach { javaRoot ->
            if (javaRoot.file.isDirectory) {
                if (javaRoot.type == JavaRoot.RootType.SOURCE) {
                    // NB: [JavaCoreProjectEnvironment#addSourcesToClasspath] calls:
                    //   1) [CoreJavaFileManager#addToClasspath], which is used to look up Java roots;
                    //   2) [CorePackageIndex#addToClasspath], which populates [PackageIndex]; and
                    //   3) [FileIndexFacade#addLibraryRoot], which conflicts with this SOURCE root when generating a library scope.
                    // Thus, here we manually call first two, which are used to:
                    //   1) create [PsiPackage] as a package resolution result; and
                    //   2) find directories by package name.
                    // With both supports, annotations defined in package-info.java can be properly propagated.
                    if (registeredRoots.add(javaRoot.file)) {
                        javaFileManager.addToClasspath(javaRoot.file)
                        corePackageIndex.addToClasspath(javaRoot.file)
                    }
                } else {
                    environment.addSourcesToClasspath(javaRoot.file)
                }
            }
        }

        javaFileManager.initialize(
            rootsIndex,
            packagePartProviders,
            SingleJavaFileRootsIndex(singleJavaFileRoots),
            true,
            null,
        )
    }
}

/** [JvmDependenciesDynamicCompoundIndex] が持つ索引の一覧（外すには中身を直接触るしかない）。無ければ null。 */
@Suppress("UNCHECKED_CAST")
private fun indicesOf(index: JvmDependenciesDynamicCompoundIndex): MutableList<Any?>? =
    try {
        JvmDependenciesDynamicCompoundIndex::class.java
            .getDeclaredField("indices")
            .apply { isAccessible = true }
            .get(index) as? MutableList<Any?>
    } catch (_: ReflectiveOperationException) {
        null
    } catch (_: RuntimeException) {
        null
    }

private fun getDefaultJdkModuleRoots(
    javaModuleFinder: CliJavaModuleFinder,
    javaModuleGraph: JavaModuleGraph,
): List<JavaRoot> {
    // In contrast to `ClasspathRootsResolver.addModularRoots`, we do not need to handle automatic Java modules because JDK modules
    // aren't automatic.
    return javaModuleGraph.getAllDependencies(javaModuleFinder.computeDefaultRootModules()).flatMap { moduleName ->
        val module = javaModuleFinder.findModule(moduleName) ?: return@flatMap emptyList<JavaRoot>()
        val result = module.getJavaModuleRoots()
        result
    }
}
