// K: 公式 KSP2 + 元の Koin Annotations（比較の基準）。KMP は commonMain のメタデータ用の構成に Processor を渡す
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain {
            // ⭐️ メタデータ用の KSP が作る commonMain の生成物を、全ターゲットから使うソースに足す
            kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
            dependencies {
                api(rw.koin.core)
                api(rw.koin.annotations)
            }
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
