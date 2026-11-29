package com.example.deferred

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol

// 持ち越しと復元の書き方（internal/rounds）
fun deferAndRestore(context: AnalysisCodegenRoundContext, classSymbol: KaClassSymbol) {
    context.defer(classSymbol.createPointer(), payload = "retry")
    // 次のラウンド: framework が新しいセッションで復元できたものだけが入る
    for (deferred in context.deferred) { /* ... */ }
}
