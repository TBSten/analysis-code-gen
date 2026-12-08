// B: analysisCodeGen の Bridge + 元の Hilt・Room・Moshi の 3 つを同じ Compilation に適用する（ADR-016・050）
plugins {
    alias(libs.plugins.android.application)
    alias(rw.plugins.hilt)
    id("me.tbsten.analysis.code.gen")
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

// 集約を Processor に任せる（RW-DAG-B2 と同じ）
hilt {
    enableAggregatingTask = false
}

analysisCodeGen {
    // Hilt の Gradle plugin は KSP のタスクにだけ次のオプションを足す。Bridge には届かないので同じものを渡す
    arg("dagger.hilt.android.internal.disableAndroidSuperclassValidation", "true")
    arg("dagger.hilt.android.internal.projectType", "APP")
    arg("dagger.fastInit", "enabled")
    compilations {
        all {
            processor(rw.hilt.compiler)
            processor(rw.room.compiler)
            processor(rw.moshi.codegen)
        }
    }
}

dependencies {
    implementation(rw.hilt.android)
    implementation(rw.room.runtime)
    implementation(rw.moshi.runtime)
    testImplementation(rw.junit)
    testImplementation(rw.robolectric)
    testImplementation(rw.androidx.test.core)
    testImplementation(kotlin("test"))
}
