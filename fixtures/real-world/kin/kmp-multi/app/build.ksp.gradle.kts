// K: 公式 KSP2 + 元の kotlin-inject（比較の基準）。KSP2 の KMP はターゲットごと（kspJvm・kspJs）に動く。:core の @Inject の型と @Scope を使う
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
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

dependencies {
    listOf("kspJvm", "kspJs").forEach { add(it, rw.kotlinInject.compiler) }
}
