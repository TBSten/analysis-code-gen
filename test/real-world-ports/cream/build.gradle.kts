// cream.kt の Native 版（RW-CRM-N1、ADR-019・037・071）。processor-api と AA は実行時にエンジンが渡すので compileOnly
plugins {
    id("acg.library")
    id("acg.analysis-api")
    id("acg.fixture-publish")
}

dependencies {
    compileOnly(project(":analysis-code-gen-processor-api"))
}

// 上流 cream-ksp から写した生成層は整形しない。context parameters の構文を今の ktlint が読めず、上流との差分も小さく保ちたい（ADR-105。ADR-062 と同じ扱い）
ktlint {
    filter {
        exclude { element ->
            val path = element.file.invariantSeparatorsPath
            val ported = listOf("/port/cream/core/", "/port/cream/feature/", "/port/cream/options/", "/port/cream/util/")
            ported.any { it in path } || path.endsWith("/port/cream/ProcessContext.kt")
        }
    }
}
