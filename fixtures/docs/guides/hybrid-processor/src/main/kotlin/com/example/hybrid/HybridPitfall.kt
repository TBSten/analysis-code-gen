package com.example.hybrid

import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import me.tbsten.analysis.code.gen.ksp.hybrid.withAnalysis
import me.tbsten.analysis.code.gen.processor.ExperimentalAnalysisCodegenApi

// 悪い例: withAnalysis の外へ KaSymbol を出す。コンパイルは通るが、ブロックの外で触ると例外になる
@OptIn(ExperimentalAnalysisCodegenApi::class)
fun leakedSymbol(function: KSFunctionDeclaration) {
    val symbol = function.withAnalysis { it } // ブロックの外で触ると例外
}
