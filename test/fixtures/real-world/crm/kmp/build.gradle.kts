// N: analysisCodeGen + cream.kt の Native 書き直し版（real-world-ports:cream、ADR-037）。
// commonMain の注釈から 1 回だけ生成し、jvm と js から使う（RW-CRM-N2）。Apple のターゲットは mac のランナーが要るので入れない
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
        commonMain { processor(rw.cream.native) }
    }
}
