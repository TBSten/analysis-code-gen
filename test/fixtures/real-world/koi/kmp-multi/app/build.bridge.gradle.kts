// B: analysisCodeGen の Bridge + 元の Koin Annotations の KSP Processor（ADR-050）。:data の @Module を取り込む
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
        commonMain { processor(rw.koin.compiler) }
    }
}
