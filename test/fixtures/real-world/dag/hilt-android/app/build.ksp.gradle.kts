// K: 公式 KSP2 + 元の Hilt（比較の基準）
plugins {
    alias(libs.plugins.android.application)
    alias(rw.plugins.hilt)
    alias(libs.plugins.ksp)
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

dependencies {
    implementation(project(":lib"))
    implementation(rw.hilt.android)
    ksp(rw.hilt.compiler)
    testImplementation(rw.junit)
    testImplementation(rw.robolectric)
    testImplementation(rw.androidx.test.core)
    testImplementation(kotlin("test"))
}
