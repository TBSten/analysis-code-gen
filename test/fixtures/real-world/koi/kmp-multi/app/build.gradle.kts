// N: analysisCodeGen + Koin Annotations の Native 書き直し版（real-world-ports:koin、ADR-037・079）。:data の @Module を取り込む
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("me.tbsten.analysis.code.gen")
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain.dependencies {
            api(project(":data"))
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

analysisCodeGen {
    sourceSets {
        commonMain { processor(rw.koin.native) }
    }
}
