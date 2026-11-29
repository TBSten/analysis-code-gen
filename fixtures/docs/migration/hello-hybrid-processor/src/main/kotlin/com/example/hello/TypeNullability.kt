package com.example.hello

import com.google.devtools.ksp.symbol.KSValueParameter
import me.tbsten.analysis.code.gen.ksp.hybrid.withAnalysis
import me.tbsten.analysis.code.gen.processor.ExperimentalAnalysisCodegenApi
import org.jetbrains.kotlin.analysis.api.components.isMarkedNullable

// KSType から withAnalysis で AA の KaType に入る
@OptIn(ExperimentalAnalysisCodegenApi::class)
fun isNullable(parameter: KSValueParameter): Boolean {
    val type = parameter.type.resolve()
    val isNullable = type.withAnalysis { kaType -> kaType.isMarkedNullable }
    return isNullable
}
