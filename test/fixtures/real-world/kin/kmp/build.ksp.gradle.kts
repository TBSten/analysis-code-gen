// K: 公式 KSP2 + 元の kotlin-inject（KMP、比較の基準）。KSP2 の KMP はターゲットごと（kspJvm など）に動く
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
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

dependencies {
    listOf("kspJvm", "kspIosSimulatorArm64", "kspJs").forEach { add(it, rw.kotlinInject.compiler) }
}
