package com.example.deferred

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol

// 悪い例: KaSymbol をフィールドに入れて次のラウンドへ持ち越す。コンパイルは通るが、次のラウンドで触ると AA が例外を投げる
abstract class BadProcessor : AnalysisCodegenProcessor {
    private val pending = mutableListOf<KaClassSymbol>() // 次のラウンドで触ると例外
}
