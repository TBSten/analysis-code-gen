// B: analysisCodeGen の Bridge + 元の Room 3（KMP の JVM ターゲット、RW-RMT-B1、ADR-161）
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    id("me.tbsten.analysis.code.gen")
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

analysisCodeGen {
    compilations {
        all { processor(rw.room3.compiler) }
    }
}
