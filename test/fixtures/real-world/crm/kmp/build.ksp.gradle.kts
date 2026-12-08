// K: 公式 KSP2 + 元の cream.kt（比較の基準）。KMP は commonMain のメタデータ用の構成に Processor を渡す
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.ksp)
}

kotlin {
    jvm()
    js { nodejs() }

    sourceSets {
        commonMain {
            // ⭐️ メタデータ用の KSP が commonMain の生成物を作る。これを commonMain のソースに足して全ターゲットから使う
            kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
            dependencies { implementation(rw.cream.runtime) }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

dependencies {
    add("kspCommonMainMetadata", rw.cream.ksp)
}

// commonMain の生成物を各ターゲットのコンパイルより前に作る（KSP の KMP の決まり）
tasks.configureEach {
    if (name != "kspCommonMainKotlinMetadata" && (name.startsWith("compile") || name.startsWith("ksp")) && name.contains("Kotlin")) {
        dependsOn("kspCommonMainKotlinMetadata")
    }
}
