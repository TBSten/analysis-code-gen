// B: analysisCodeGen の Bridge + 元の Hilt（Android は Variant を Compilation として扱う。ADR-016・050）
plugins {
    alias(libs.plugins.android.application)
    alias(rw.plugins.hilt)
    id("me.tbsten.analysis.code.gen")
}

android {
    namespace = "sample.hilt.app"
    compileSdk = 36
    defaultConfig {
        minSdk = 24
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// 集約を Processor に任せ、KSP と Bridge で同じ生成を比べる（集約タスクは javac の Processor を別に流すため使わない）
hilt {
    enableAggregatingTask = false
}

analysisCodeGen {
    // Hilt の Gradle plugin は KSP のタスクにだけ次のオプションを足す。Bridge には届かないので同じものを渡す
    arg("dagger.hilt.android.internal.disableAndroidSuperclassValidation", "true")
    arg("dagger.hilt.android.internal.projectType", "APP")
    arg("dagger.fastInit", "enabled")
    compilations {
        all { processor(rw.hilt.compiler) }
    }
}

dependencies {
    implementation(project(":lib"))
    implementation(rw.hilt.android)
    testImplementation(rw.junit)
    testImplementation(rw.robolectric)
    testImplementation(rw.androidx.test.core)
    testImplementation(kotlin("test"))
}
