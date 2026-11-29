package com.example.hello

import me.tbsten.analysis.code.gen.testing.TestEngine
import me.tbsten.analysis.code.gen.testing.runCodegenTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SOURCE = "package com.example\n\nannotation class Hello\n\n@Hello class Greeter"

class HelloProcessorTest {
    @Test
    fun `Hello の付いたクラスに拡張関数が生成される`() {
        val result =
            runCodegenTest(TestEngine.Ksp2) {
                kotlin("com/example/Greeter.kt", SOURCE)
                ksp(HelloSymbolProcessorProvider())
            }
        assertTrue(result.isSuccess, result.messages)
        assertEquals(listOf("GreeterHello.kt"), result.generatedFiles.keys.map { it.substringAfterLast('/') })
    }

    @Test
    fun `生成された関数を呼べる`() {
        val result =
            runCodegenTest(TestEngine.Ksp2) {
                kotlin("com/example/Greeter.kt", SOURCE)
                kotlin("com/example/Use.kt", "package com.example\n\nfun use(): String = Greeter().hello()")
                ksp(HelloSymbolProcessorProvider())
            }
        assertTrue(result.isSuccess, result.messages)
        val message = result.classLoader.loadClass("com.example.UseKt").getMethod("use").invoke(null)
        assertTrue(message == "Hello, Greeter!")
    }
}
