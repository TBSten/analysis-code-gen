// K: 公式 KSP2 + 元の Koin Annotations（比較の基準）。:data の @Module を取り込む
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain {
            kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
            dependencies { api(project(":data")) }
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

dependencies {
    add("kspCommonMainMetadata", rw.koin.compiler)
}

tasks.configureEach {
    if (name != "kspCommonMainKotlinMetadata" && (name.startsWith("compile") || name.startsWith("ksp")) && name.contains("Kotlin")) {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}
