package com.example.builder

import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext

// ラウンドの入力にあるファイル集合
fun fileSets(context: AnalysisCodegenRoundContext) {
    context.allFiles          // 処理対象の Kotlin ファイル全部
    context.newFiles          // このラウンドで処理すべきもの
    context.sourceSet.visibleFiles // 解析で見える上流のファイルも含めたもの
}
