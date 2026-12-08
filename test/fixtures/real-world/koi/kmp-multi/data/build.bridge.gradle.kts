// B: analysisCodeGen の Bridge + 元の Koin Annotations の KSP Processor（ADR-050）。commonMain の @Module から 1 回だけ生成する
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("me.tbsten.analysis.code.gen")
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain.dependencies {
            api(rw.koin.core)
            api(rw.koin.annotations)
        }
    }
}

analysisCodeGen {
    sourceSets {
        commonMain { processor(rw.koin.compiler) }
    }
}
