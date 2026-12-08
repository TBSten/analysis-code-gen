// K: 公式 KSP2 + 元の Room 3（KMP の JVM ターゲット、比較の基準）。KSP2 の KMP はターゲットごと（kspJvm）に動く
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm()

    // expect object NoteDatabaseConstructor の Beta 警告を出さない（警告の文面が `e: ` を含み、エラーの検査と紛れるため）
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        commonMain.dependencies {
            implementation(rw.room3.runtime)
            implementation(rw.sqlite.bundled)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(rw.coroutines.core)
        }
    }
}

dependencies {
    add("kspJvm", rw.room3.compiler)
}
