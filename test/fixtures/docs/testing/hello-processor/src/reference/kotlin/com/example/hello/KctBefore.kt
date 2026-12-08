// ビルドしない参考ソース: kotlin-compile-testing（kct）の KSP のテスト（移行前）。
// 本家の版は analysisCodeGen の Kotlin に合わない。ビルドして比べる移行前後のプロジェクトは ACG-84（TST-08）で test/fixtures/docs/migrate-kct に置く
package com.example.hello

import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.symbolProcessorProviders

fun kctBefore(source: String) {
    // 移行前（kct）
    val result = KotlinCompilation().apply {
        sources = listOf(SourceFile.kotlin("Greeter.kt", source))
        symbolProcessorProviders = mutableListOf(HelloSymbolProcessorProvider())
    }.compile()
}
