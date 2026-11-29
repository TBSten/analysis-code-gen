import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

// Gradle plugin モジュール
plugins {
    id("acg.jvm")
    `java-gradle-plugin`
}

kotlin {
    explicitApi()
}

// 公開 API の互換性検査（API-15、ADR-038）。plugin の DSL だけが公開範囲（ADR-012）。dump は acg.library と同じ場所・同じ更新手順
if (project.name == "analysis-code-gen-gradle-plugin") {
    kotlin {
        @OptIn(ExperimentalAbiValidation::class)
        // abiValidation { } を呼ぶと有効になる（KGP 2.4）。既定の dump は <module>/api/<module>.api
        abiValidation { }
    }
    tasks.named("check") { dependsOn("checkLegacyAbi") }
}
