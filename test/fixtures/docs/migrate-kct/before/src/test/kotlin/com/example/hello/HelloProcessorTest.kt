package com.example.hello

import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.sourcesGeneratedBySymbolProcessor
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SOURCE = "package com.example\n\nannotation class Hello\n\n@Hello class Greeter"

@OptIn(ExperimentalCompilerApi::class)
class HelloProcessorTest {
    @Test
    fun `Hello の付いたクラスに拡張関数が生成される`() {
        val result =
            KotlinCompilation()
                .apply {
                    sources = listOf(SourceFile.kotlin("Greeter.kt", SOURCE))
                    inheritClassPath = true
                    configureKsp { symbolProcessorProviders += HelloSymbolProcessorProvider() }
                }.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val generated = result.sourcesGeneratedBySymbolProcessor.map { it.name }.toList()
        assertEquals(listOf("GreeterHello.kt"), generated)
    }

    @Test
    fun `生成された関数を呼べる`() {
        val result =
            KotlinCompilation()
                .apply {
                    sources =
                        listOf(
                            SourceFile.kotlin("Greeter.kt", SOURCE),
                            SourceFile.kotlin("Use.kt", "package com.example\n\nfun use(): String = Greeter().hello()"),
                        )
                    inheritClassPath = true
                    configureKsp { symbolProcessorProviders += HelloSymbolProcessorProvider() }
                }.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val message = result.classLoader.loadClass("com.example.UseKt").getMethod("use").invoke(null)
        assertTrue(message == "Hello, Greeter!")
    }
}
