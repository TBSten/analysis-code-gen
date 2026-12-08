// B: analysisCodeGen + Bridge + 元の kotlin-inject（ADR-050）。:core の @Inject の型と @Scope を使う。commonMain から 1 回だけ生成する
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("me.tbsten.analysis.code.gen")
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain.dependencies {
            api(project(":core"))
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

analysisCodeGen {
    sourceSets {
        commonMain { processor(rw.kotlinInject.compiler) }
    }
}
