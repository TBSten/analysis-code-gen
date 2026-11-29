// K: 公式 KSP2 + 元の Room（比較の基準）
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
}

android {
    namespace = "sample.room"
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

ksp {
    // スキーマ JSON は生成物と一緒に Bridge と比べる（RW-ROM-B2）
    arg("room.schemaLocation", file("schemas-ksp").absolutePath)
}

// ⭐️ Debug と Release が同じ schemaLocation を同時に読み書きして壊れる（EOF）のを避けるため、順に流す。B 側にも同じ順を課す
tasks
    .matching { it.name == "kspReleaseKotlin" }
    .configureEach { mustRunAfter(tasks.matching { it.name == "kspDebugKotlin" }) }

dependencies {
    implementation(rw.room.runtime)
    testImplementation(rw.junit)
    testImplementation(rw.robolectric)
    testImplementation(rw.androidx.test.core)
    testImplementation(kotlin("test"))
    ksp(rw.room.compiler)
}
