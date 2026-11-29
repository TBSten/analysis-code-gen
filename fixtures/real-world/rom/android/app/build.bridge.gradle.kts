// B: analysisCodeGen の Bridge + 元の Room（Android は Variant を Compilation として扱う。ADR-016・050）
plugins {
    alias(libs.plugins.android.application)
    id("me.tbsten.analysis.code.gen")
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

analysisCodeGen {
    // スキーマ JSON は生成物と一緒に KSP2 と比べる（RW-ROM-B2）
    arg("room.schemaLocation", file("schemas-bridge").absolutePath)
    compilations {
        all { processor(rw.room.compiler) }
    }
}

// ⭐️ Debug と Release が同じ schemaLocation を同時に読み書きして壊れるのを避けるため、順に流す。K 側にも同じ順を課す
private fun String.isBridgeUnit(variant: String) =
    startsWith("analysisCodeGen") && endsWith("Compilation") && contains(variant) && !contains("Test")

tasks
    .matching { it.name.isBridgeUnit("Release") }
    .configureEach { mustRunAfter(tasks.matching { it.name.isBridgeUnit("Debug") }) }

dependencies {
    implementation(rw.room.runtime)
    testImplementation(rw.junit)
    testImplementation(rw.robolectric)
    testImplementation(rw.androidx.test.core)
    testImplementation(kotlin("test"))
}
