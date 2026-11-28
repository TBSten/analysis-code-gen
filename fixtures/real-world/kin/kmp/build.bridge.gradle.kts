// B: analysisCodeGen の Bridge + 元の kotlin-inject（KMP、RW-KIN-B4、ADR-050・088）
// KSP2 の KMP は Compilation ごと（kspJvm・kspIosSimulatorArm64・kspJs）に動くので、Compatible モードも Compilation 単位で動かす（ADR-016・017）
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("me.tbsten.analysis.code.gen")
}

kotlin {
    jvm()
    iosSimulatorArm64()
    js { nodejs() }

    sourceSets {
        commonMain.dependencies {
            implementation(rw.kotlinInject.runtimeKmp)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

analysisCodeGen {
    compilations {
        all { processor(rw.kotlinInject.compiler) }
    }
}
