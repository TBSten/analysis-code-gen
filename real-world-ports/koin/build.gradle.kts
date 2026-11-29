// Koin Annotations の Native 版（RW-KOI-N1・N2、XD-12・14、ADR-019・037・103）。processor-api と AA は実行時にエンジンが渡すので compileOnly。
// 上流の生成層（scanner・metadata・generator・verify）は写したコードで、同じパッケージに、KSP の型を置き換える値（KoinModel.kt・KoinResolver.kt・KoinOutput.kt）がある
plugins {
    id("acg.library")
    id("acg.analysis-api")
    id("acg.fixture-publish")
}

dependencies {
    compileOnly(project(":analysis-code-gen-processor-api"))
}

// 上流から写したコード（Ported-From を持つファイル）は整形しない（上流の書式のまま、差分を小さく保つ）
val portedFileNames =
    fileTree("src/main/kotlin")
        .files
        .filter { file -> file.useLines { lines -> lines.take(40).any { "// Ported-From:" in it } } }
        .map { it.name }

ktlint {
    filter {
        portedFileNames.forEach { exclude("**/$it") }
    }
}
