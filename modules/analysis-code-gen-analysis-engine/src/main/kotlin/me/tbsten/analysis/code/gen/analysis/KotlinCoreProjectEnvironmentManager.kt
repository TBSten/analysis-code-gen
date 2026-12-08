/*
 * Copyright 2026 Google LLC
 * Copyright 2010-2026 JetBrains s.r.o. and Kotlin Programming Language contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/main/kotlin/com/google/devtools/ksp/common/KotlinCoreProjectEnvironmentManager.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: ktlint で整形。パッケージ名を変更。ラウンドをまたいで環境を保つため、withKotlinCoreProjectEnvironment の代わりに開く（open）と閉じる（close）を分けた。ビルドをまたいで保つとき用に releaseOpenFiles を足した（ADR-140）。jar 1 つぶんの目次だけを捨てる invalidateJars を足した（ADR-143）

package me.tbsten.analysis.code.gen.analysis

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.impl.ZipHandler
import com.intellij.openapi.vfs.impl.jar.CoreJarFileSystem
import org.jetbrains.kotlin.analysis.api.standalone.base.projectStructure.StandaloneProjectFactory
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreApplicationEnvironmentMode
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreProjectEnvironment
import java.io.File

internal object KotlinCoreProjectEnvironmentManager {
    /** 開いた環境と、閉じるときに破棄する Disposable の組。 */
    internal class Lease(
        val environment: KotlinCoreProjectEnvironment,
        val projectDisposable: Disposable,
    )

    /**
     * [KotlinCoreProjectEnvironment] を開く。閉じるまでラウンドをまたいで使う（ADR-010）。
     *
     * 上流の withKotlinCoreProjectEnvironment と同じく、[CoreJarFileSystem] のハンドラは
     * 並行に開いている環境がすべて閉じたときにだけ片付ける（https://github.com/google/ksp/issues/3286）。
     */
    internal fun open(): Lease {
        val projectDisposable = Disposer.newDisposable("StandaloneAnalysisAPISession.project")
        val kotlinCoreProjectEnvironment = createKotlinCoreProjectEnvironment(projectDisposable)
        synchronized(activeExecutionsLock) {
            activeExecutions++
            try {
                trackJarFileSystem(kotlinCoreProjectEnvironment, projectDisposable)
            } catch (e: Throwable) {
                activeExecutions--
                throw e
            }
        }
        return Lease(kotlinCoreProjectEnvironment, projectDisposable)
    }

    /** [open] で開いた環境を閉じる。最後の 1 つなら JAR のハンドラも片付ける。 */
    internal fun close(lease: Lease) {
        var exception: Throwable? = null
        try {
            dispose(lease.projectDisposable)
        } catch (e: Throwable) {
            exception = e
            throw e
        } finally {
            synchronized(activeExecutionsLock) {
                if (--activeExecutions == 0) {
                    try {
                        cleanUpJarFileSystems()
                    } catch (e: Throwable) {
                        if (exception != null) exception.addSuppressed(e) else throw e
                    }
                }
            }
        }
    }

    /**
     * 開いている環境を残したまま、jar の OS のファイルハンドルだけ閉じる（ビルドをまたいで環境を保つとき。ADR-140）。
     * jar の目次は残り、中身は次に読むときに開き直される。Windows で jar を消せなくならないようにするため。
     */
    internal fun releaseOpenFiles() {
        ZipHandler.clearFileAccessorCache()
    }

    /**
     * 共有している jar の目次のうち、[paths] の jar のぶんだけを捨てる（その jar が作り直されたとき。ADR-143）。
     * 全部を捨てるには、開いている環境をすべて閉じるしかない。他の jar の目次を残して、関係のない環境を使い続けるために使う。
     * [CoreJarFileSystem] の内部の Map を直接触るので、見つからない版では false を返し、呼び出し側は全部閉じる。
     */
    internal fun invalidateJars(paths: Collection<String>): Boolean {
        if (paths.isEmpty()) return true
        return try {
            val field = CoreJarFileSystem::class.java.getDeclaredField("myHandlers").apply { isAccessible = true }
            val targets =
                paths
                    .map {
                        File(it)
                            .absoluteFile
                            .toPath()
                            .normalize()
                            .toString()
                    }.toSet()
            synchronized(activeExecutionsLock) {
                jarFileSystemsToClear.forEach { fileSystem ->
                    @Suppress("UNCHECKED_CAST")
                    val handlers = field.get(fileSystem) as MutableMap<String, *>
                    handlers.keys
                        .filter { key ->
                            File(key)
                                .absoluteFile
                                .toPath()
                                .normalize()
                                .toString() in targets
                        }.forEach { handlers.remove(it) }
                }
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

    private fun cleanUpJarFileSystems() {
        var exception: Throwable? = null
        try {
            jarFileSystemsToClear.forEach { jarFileSystem ->
                try {
                    jarFileSystem.clearHandlersCache()
                } catch (e: Throwable) {
                    // Catch exceptions to clear all elements in `jarFileSystemsToClear`, i.e., we want
                    // to avoid stopping iterating after the first exception.
                    if (exception == null) {
                        exception = e
                    } else {
                        exception.addSuppressed(e)
                    }
                }
            }

            // If there was an exception, throw it.
            if (exception != null) {
                throw exception
            }
        } finally {
            jarFileSystemsToClear.clear()
            try {
                // CoreJarFileSystem.myHandlers uses ConcurrentFactoryMap, which can construct
                // duplicate CoreJarHandler instances on concurrent lookups of an uncached JAR
                // and discard the loser via putIfAbsent. Because each CoreJarHandler opens a
                // ZipFile in ZipHandler's static cache (keyed by handler identity),
                // clearHandlersCache() only closes the winning handler. Also clear
                // ZipHandler's cache to close any orphaned ZipFile handles when the
                // application environment stays alive across runs.
                ZipHandler.clearFileAccessorCache()
            } catch (e: Throwable) {
                // N.B: We suppress the exception `e` from `ZipHandler.clearFileAccessorCache` if
                // previously `jarFileSystemsToClear.forEach(CoreJarFileSystem::clearHandlersCache)` threw.
                // This is done to prevent masking the real exception.
                if (exception == null) {
                    throw e
                } else {
                    exception.addSuppressed(e)
                }
            }
        }
    }

    private fun trackJarFileSystem(
        kotlinCoreProjectEnvironment: KotlinCoreProjectEnvironment,
        projectDisposable: Disposable,
    ) = runActionAndDisposeInCaseOfError(projectDisposable) {
        (kotlinCoreProjectEnvironment.environment.jarFileSystem as? CoreJarFileSystem)?.let {
            jarFileSystemsToClear.add(it)
        }
    }

    private fun createKotlinCoreProjectEnvironment(projectDisposable: Disposable): KotlinCoreProjectEnvironment =
        runActionAndDisposeInCaseOfError(projectDisposable) {
            StandaloneProjectFactory.createProjectEnvironment(
                projectDisposable,
                KotlinCoreApplicationEnvironmentMode.Production,
            )
        }

    private inline fun <T> runActionAndDisposeInCaseOfError(
        projectDisposable: Disposable,
        action: () -> T,
    ): T =
        try {
            action()
        } catch (e: Throwable) {
            // Dispose projectDisposable in case of exception to prevent resource leak
            disposeSuppressed(e, projectDisposable)
            throw e
        }

    private fun disposeSuppressed(
        e: Throwable,
        projectDisposable: Disposable,
    ) {
        suppressBecauseOf(e) {
            dispose(projectDisposable)
        }
    }

    private fun dispose(projectDisposable: Disposable) {
        IntelliJManager.maybeRunInWriteAction {
            Disposer.dispose(projectDisposable)
        }
    }

    private inline fun suppressBecauseOf(
        e: Throwable,
        actionToSuppress: () -> Unit,
    ): Unit =
        try {
            actionToSuppress()
        } catch (suppressedThrowable: Throwable) {
            e.addSuppressed(suppressedThrowable)
        }

    private val activeExecutionsLock = Any()
    private var activeExecutions = 0

    private val jarFileSystemsToClear = mutableSetOf<CoreJarFileSystem>()
}
