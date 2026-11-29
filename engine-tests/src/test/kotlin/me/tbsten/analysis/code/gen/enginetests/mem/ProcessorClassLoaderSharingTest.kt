@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.mem

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import me.tbsten.analysis.code.gen.engine.ClasspathProcessorComponent
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import java.io.File
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

// Processor の ClassLoader の使い回し（ADR-112）。Gradle の daemon だけが有効にする `shared` の振る舞いを確かめる補助テスト。

/** `META-INF/services/svc.Provider` に [impl] を 1 行書いただけの JAR。 */
private fun serviceJar(impl: String): File {
    val jar = Files.createTempFile("acg-shared-loader", ".jar").toFile()
    JarOutputStream(jar.outputStream()).use { out ->
        out.putNextEntry(JarEntry("META-INF/services/svc.Provider"))
        out.write("$impl\n".toByteArray())
        out.closeEntry()
    }
    return jar
}

class ProcessorClassLoaderSharingTest :
    IntegrationSpec({
        "shared で shareClassLoader を呼んだ component は、同じ JAR の組の ClassLoader とサービス一覧を使い回す" {
            val jar = serviceJar("a.A")
            val first = ClasspathProcessorComponent("c1", listOf(jar), shared = true).apply { shareClassLoader() }
            val second = ClasspathProcessorComponent("c2", listOf(jar), shared = true).apply { shareClassLoader() }

            second.classLoader shouldBeSameInstanceAs first.classLoader
            second.serviceClassNames("svc.Provider") shouldBeSameInstanceAs first.serviceClassNames("svc.Provider")
            first.serviceClassNames("svc.Provider") shouldBe listOf("a.A")
        }

        "shareClassLoader を呼ばない component は、shared でも ClassLoader を自分で持つ（Native は毎回読み直す）" {
            val jar = serviceJar("a.A")
            val shared = ClasspathProcessorComponent("c1", listOf(jar), shared = true).apply { shareClassLoader() }
            val own = ClasspathProcessorComponent("c2", listOf(jar), shared = true)

            own.classLoader shouldNotBeSameInstanceAs shared.classLoader
            // サービスの一覧は共有してよい（JAR の中身だけで決まる）
            own.serviceClassNames("svc.Provider") shouldBeSameInstanceAs shared.serviceClassNames("svc.Provider")
        }

        "shared でないときは、shareClassLoader を呼んでも毎回別の ClassLoader" {
            val jar = serviceJar("a.A")
            val first = ClasspathProcessorComponent("c1", listOf(jar)).apply { shareClassLoader() }
            val second = ClasspathProcessorComponent("c2", listOf(jar)).apply { shareClassLoader() }

            second.classLoader shouldNotBeSameInstanceAs first.classLoader
        }

        "JAR を作り直すと（サイズか更新時刻が変わると）別の ClassLoader になる" {
            val jar = serviceJar("a.A")
            val before = ClasspathProcessorComponent("c1", listOf(jar), shared = true).apply { shareClassLoader() }

            jar.setLastModified(jar.lastModified() + 10_000)
            val after = ClasspathProcessorComponent("c2", listOf(jar), shared = true).apply { shareClassLoader() }

            after.classLoader shouldNotBeSameInstanceAs before.classLoader
        }
    })
