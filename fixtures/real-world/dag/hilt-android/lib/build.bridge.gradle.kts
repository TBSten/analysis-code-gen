// B: :lib の @InstallIn モジュールを Bridge + 元の Hilt で処理する（:app が集約する）
plugins {
    alias(libs.plugins.android.library)
    id("me.tbsten.analysis.code.gen")
}

android {
    namespace = "sample.hilt.lib"
    compileSdk = 36
    defaultConfig {
        minSdk = 24
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

analysisCodeGen {
    arg("dagger.hilt.android.internal.projectType", "LIBRARY")
    compilations {
        all { processor(rw.hilt.compiler) }
    }
}

dependencies {
    api(rw.hilt.android)
}
