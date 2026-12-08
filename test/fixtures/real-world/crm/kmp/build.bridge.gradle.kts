// B: analysisCodeGen の Bridge + 元の cream.kt（KSP の Processor なので Bridge が自動で有効になる。ADR-050）
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("me.tbsten.analysis.code.gen")
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain.dependencies {
            implementation(rw.cream.runtime)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

analysisCodeGen {
    sourceSets {
        commonMain { processor(rw.cream.ksp) }
    }
}
