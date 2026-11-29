// K: 公式 KSP2 + 元の Hilt・Room・Moshi（比較の基準）
plugins {
    alias(libs.plugins.android.application)
    alias(rw.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "sample.combo"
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

hilt {
    enableAggregatingTask = false
}

dependencies {
    implementation(rw.hilt.android)
    implementation(rw.room.runtime)
    implementation(rw.moshi.runtime)
    ksp(rw.hilt.compiler)
    ksp(rw.room.compiler)
    ksp(rw.moshi.codegen)
    testImplementation(rw.junit)
    testImplementation(rw.robolectric)
    testImplementation(rw.androidx.test.core)
    testImplementation(kotlin("test"))
}
