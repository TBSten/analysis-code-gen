import me.tbsten.analysis.code.gen.gradle.KspProcessingMode

plugins {
    kotlin("jvm")
    id("me.tbsten.analysis.code.gen")
}

analysisCodeGen {
    kspBridge {
        processingMode = KspProcessingMode.SourceSet
    }
}
