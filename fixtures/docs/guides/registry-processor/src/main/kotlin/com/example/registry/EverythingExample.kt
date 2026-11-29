package com.example.registry

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.Dependencies

// 迷ったときの書き方: Dependencies.all は、処理対象のどれかが変わるたびに作り直す
fun generateEverything(context: AnalysisCodegenRoundContext, pkg: String, content: String) {
    context.codeGenerator.generateKotlin(
        packageName = pkg,
        fileName = "Everything",
        dependencies = Dependencies.all, // 遅いが、宣言漏れが起きない
        content = content,
    )
}
