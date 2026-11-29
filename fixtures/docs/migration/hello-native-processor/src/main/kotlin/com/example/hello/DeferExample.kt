package com.example.hello

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol

fun deferExample(context: AnalysisCodegenRoundContext, classSymbol: KaClassSymbol) {
    // 持ち越すときは KaSymbol ではなく Pointer を渡す
    context.defer(classSymbol.createPointer())
}
