// 上流 Processor 自身のテストスイートを Bridge で流すための初期化スクリプト（RW-*-B3、ADR-037・ADR-100）。
// 上流のビルドスクリプトは触らず、環境の違いだけをここで吸収する。KSP から Bridge への書き換え（plugin の差し替え・Processor の付け替え・
// Kotlin と KSP の版）は `test/fixtures/real-world/upstream/<id>.patch` と UpstreamSuite が受け持ち、上流のコミットに当ててからこの script を渡す。
//
// やること:
// - plugin `me.tbsten.analysis.code.gen` の取得元（build/fixture-repo）と、Analysis API・IntelliJ Platform の取得元を足す
// - Maven Central のミラー（-Pacg.mavenMirror。クラウド環境向け）を最優先にする
//
// プロパティ（テストの gradleArgs が渡す。手で動かすときは -Pacg.repoRoot=<リポジトリのルート> だけでよい）:
//   acg.repoRoot / acg.fixture.repo / acg.fixture.version / acg.mavenMirror
import java.util.Properties

// 上流が includeBuild する別ビルド（buildLogic など）には -P が渡らない。acg.repoRoot が無いビルドでは何もしない
if (gradle.startParameter.projectProperties["acg.repoRoot"] != null) {
    fun prop(name: String): String? = gradle.startParameter.projectProperties[name]?.takeIf { it.isNotBlank() }

    val repoRoot = File(prop("acg.repoRoot")!!)
    val fixtureRepo: File = prop("acg.fixture.repo")?.let(::File) ?: File(repoRoot, "build/fixture-repo")
    val acgVersion: String =
        prop("acg.fixture.version")
            ?: Properties().also { p -> File(repoRoot, "gradle.properties").inputStream().use(p::load) }.getProperty("acg.version")
    val mavenMirror: String? = prop("acg.mavenMirror")

    // [withAnalysisApi] が false のとき（pluginManagement）は exclusiveContent を使わない。使うと上流の buildscript { repositories } と両立しない
    fun RepositoryHandler.acgRepositories(withAnalysisApi: Boolean = true) {
        mavenMirror?.let { mirror -> maven { url = uri(mirror) } }
        maven {
            name = "fixtureRepo"
            url = fixtureRepo.toURI()
            content { includeGroupAndSubgroups("me.tbsten.analysis.code.gen") }
        }
        if (!withAnalysisApi) return
        // Analysis API と IntelliJ Platform（plugin が Worker で使う。docs のインストールと同じ。ADR-063）
        exclusiveContent {
            forRepository { maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies") }
            filter { includeModuleByRegex("org\\.jetbrains\\.kotlin", ".*-for-ide") }
        }
        exclusiveContent {
            forRepository { maven("https://www.jetbrains.com/intellij-repository/releases") }
            filter {
                includeGroup("com.jetbrains.intellij.platform")
                includeGroup("com.jetbrains.intellij.java")
            }
        }
        maven {
            url = uri("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
            content { includeGroupByRegex("org\\.jetbrains\\.intellij\\.deps.*") }
        }
    }

    // beforeSettings: 上流の settings より前に足し、ミラーを最優先にする
    gradle.beforeSettings {
        pluginManagement.repositories { acgRepositories(withAnalysisApi = false) }
        pluginManagement.resolutionStrategy.eachPlugin {
            if (requested.id.id.startsWith("me.tbsten.analysis.code.gen")) useVersion(acgVersion)
        }
        dependencyResolutionManagement.repositories { acgRepositories() }
    }

    // プロジェクト側にリポジトリを書く上流（allprojects { repositories { } }）は settings の取得元を見なくなるので、同じものを足す。
    // 何も書かないプロジェクトに足すと settings の取得元が無視されるため、書いてあるものだけに足す
    gradle.afterProject {
        if (repositories.isNotEmpty()) repositories.acgRepositories()
    }
}
