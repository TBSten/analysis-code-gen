// N: analysisCodeGen + Koin Annotations の Native 書き直し版（real-world-ports:koin、ADR-037・079）。commonMain の @Module から 1 回だけ生成する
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
        commonMain { processor(rw.koin.native) }
    }
}
