import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

// 利用者に公開するライブラリモジュール。公開 API は明示（explicitApi）
plugins {
    id("acg.jvm")
    `java-library`
}

kotlin {
    explicitApi()
}

// 公開 API の互換性検査（API-15、ADR-038、ADR-012 の「BCV 対象」）。KGP 組み込みの ABI 検査を、利用者に公開するモジュールだけで有効にする。
// dump は <module>/api/<module>.api。公開 API を変えたら `./gradlew updateLegacyAbi` で dump を更新し、差分をレビューで見る。
// 内部モジュール（engine など）は互換性を保証しないので対象にしない。公開モジュールを足すときはここと acg.gradle-plugin の一覧に足す
val abiCheckedModules = setOf("analysis-code-gen-processor-api", "analysis-code-gen-testing", "analysis-code-gen-ksp-bridge-api")
if (project.name in abiCheckedModules) {
    kotlin {
        @OptIn(ExperimentalAbiValidation::class)
        // abiValidation { } を呼ぶと有効になる（KGP 2.4）。既定の dump は <module>/api/<module>.api
        abiValidation { }
    }
    // check（= build）に含める。dump とずれた変更は checkLegacyAbi が落とす
    tasks.named("check") { dependsOn("checkLegacyAbi") }
}
