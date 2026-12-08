// フィクスチャ共通の settings（ADR-027）。各フィクスチャの settings.gradle.kts が
//   pluginManagement { includeBuild("../build-support") }
//   plugins { id("acg.fixture-settings") }
// と書いて使う。やること:
// - リポジトリ: build/fixture-repo（./gradlew publishFixtureDeps で作る）・Maven Central・Google
// - version catalog: libs（リポジトリの gradle/libs.versions.toml）と acg（テスト用 Processor の座標）
// - plugin `me.tbsten.analysis.code.gen*` の版をリポジトリの acg.version にそろえる
// - version catalog: rw（実用 Processor のサンプル test/fixtures/real-world の座標。ADR-019・037）
// - -Pacg.fixture.engine=ksp のとき、各プロジェクトのビルドスクリプトを build.ksp.gradle.kts に、
//   bridge のとき build.bridge.gradle.kts に切り替える（ADR-037）
//
// プロパティ:
//   acg.fixture.engine  acg（既定。公開 DSL）/ native（acg と同じ。実用 Processor の Native 書き直し版）/
//                       bridge（公開 DSL + KSP の Processor を Bridge で）/ ksp（KSP2 + テスト用 Processor の KSP 版）
//   acg.kotlin          利用者の Kotlin（KGP）の版。省略時は catalog の kotlin（ADR-011）。存在しない新しすぎる版（対応一覧の最新より
//                       新しいメジャー）は KGP を取れないので catalog の版で動かし、plugin には -Pacg.kotlin のとおりの版として診断させる（VER-01）
//   acg.agp             AGP の版。省略時は catalog の agp（VER-03、gradle/agp-versions.txt）
//   acg.mavenMirror     Maven Central のミラー。あれば最初に見る（429 を返すクラウド環境向け。ADR-025）
//   acg.processor.<ID>.version  実用 Processor の版。省略時は <repoRoot>/fixtures/processors/processors.toml の値
//   acg.repoRoot        リポジトリのルート。省略時は上へたどって探す
//   acg.fixture.repo    fixture-repo の場所。省略時は <repoRoot>/build/fixture-repo
//   acg.fixture.version テスト用 Processor と plugin の版。省略時は <repoRoot>/gradle.properties の acg.version
import java.util.Properties

val repoRoot: File =
    providers.gradleProperty("acg.repoRoot").orNull?.let(::File)
        ?: generateSequence(settingsDir) { it.parentFile }
            .firstOrNull { File(it, "test/fixtures/processors/processors.toml").isFile && File(it, "gradle/libs.versions.toml").isFile }
        ?: error("analysis-code-gen のリポジトリのルートが見つからない。-Pacg.repoRoot=<path> を指定する")

val engine: String = providers.gradleProperty("acg.fixture.engine").orNull ?: "acg"
require(engine in setOf("acg", "native", "bridge", "ksp")) { "acg.fixture.engine は acg / native / bridge / ksp のどれか: $engine" }

val acgVersion: String =
    providers.gradleProperty("acg.fixture.version").orNull
        ?: Properties().also { props -> File(repoRoot, "gradle.properties").inputStream().use(props::load) }.getProperty("acg.version")

val fixtureRepo: File = providers.gradleProperty("acg.fixture.repo").orNull?.let(::File) ?: File(repoRoot, "build/fixture-repo")

// 実用 Processor の版（ADR-019）。テストは -Pacg.processor.<ID>.version で渡す。手で動かすときは processors.toml から読む
val processorVersionsInToml: Map<String, String> =
    File(repoRoot, "test/fixtures/processors/processors.toml")
        .readText()
        .split("[[processor]]")
        .drop(1)
        .associate { block ->
            fun value(key: String) =
                Regex("""(?m)^$key\s*=\s*"([^"]*)"""").find(block)?.groupValues?.get(1)
                    ?: error("processors.toml の $key が無い: $block")
            value("id") to value("version")
        }

fun processorVersion(id: String): String =
    providers.gradleProperty("acg.processor.$id.version").orNull
        ?: processorVersionsInToml[id]
        ?: error("processors.toml に $id が無い")

// -Pacg.kotlin / -Pacg.agp で catalog の版を差し替えた写しを作る。版の指定が無ければ catalog をそのまま使う
val libsCatalog: File =
    run {
        val kotlin = providers.gradleProperty("acg.kotlin").orNull?.takeIf { it.isNotBlank() }
        val agp = providers.gradleProperty("acg.agp").orNull?.takeIf { it.isNotBlank() }
        val original = File(repoRoot, "gradle/libs.versions.toml")
        // KGP が存在しない新しすぎる版は取れない。対応一覧の最新より大きいメジャーは差し替えない
        val latestMajor =
            File(repoRoot, "gradle/kotlin-versions.txt")
                .readLines()
                .map { it.substringBefore('#').trim() }
                .filter { it.isNotEmpty() }
                .maxOf { it.substringBefore('.').toInt() }
        val replaceKotlin = kotlin?.takeIf { (it.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE) <= latestMajor }
        if (replaceKotlin == null && agp == null) {
            original
        } else {
            var text = original.readText()
            fun replaceVersion(
                key: String,
                value: String?,
            ) {
                if (value != null) text = text.replace(Regex("""(?m)^$key\s*=\s*"[^"]*""""), "$key = \"$value\"")
            }
            replaceVersion("kotlin", replaceKotlin)
            replaceVersion("agp", agp)
            File(settingsDir, ".acg/libs.versions.toml").also { file ->
                file.parentFile.mkdirs()
                if (!file.isFile || file.readText() != text) file.writeText(text)
            }
        }
    }

val mavenMirror: String? = providers.gradleProperty("acg.mavenMirror").orNull?.takeIf { it.isNotBlank() }

fun RepositoryHandler.fixtureRepositories() {
    mavenMirror?.let { mirror -> maven { url = uri(mirror) } }
    maven {
        name = "fixtureRepo"
        url = fixtureRepo.toURI()
        content { includeGroupAndSubgroups("me.tbsten.analysis.code.gen") }
    }
    // Analysis API と IntelliJ Platform（plugin が Worker で使う。docs のインストールと同じ。ADR-063）。
    // ここにしか無いものは exclusiveContent にして Maven Central に問い合わせない（Central の 429 で解決が止まるため）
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
    mavenCentral()
    google()
    maven {
        url = uri("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
        content { includeGroupByRegex("org\\.jetbrains\\.intellij\\.deps.*") }
    }
}

// Robolectric はテスト JVM の中で android-all などを Maven Central から自分で取る（Gradle の依存解決を通らない）。
// 共有 IP の 429 で RW-CMB-03・RW-ROM-B1・RW-DAG-B2 が落ちたので（2026-12-03）、ミラーがあればテスト JVM にも渡す（ADR-133）
// （スクリプト本体の値を握ると configuration cache に載せられないので、ローカルの val に写して渡す）
run {
    val mirror = mavenMirror ?: return@run
    gradle.lifecycle.beforeProject {
        tasks.withType<Test>().configureEach {
            systemProperty("robolectric.dependency.repo.id", "acg-mirror")
            systemProperty("robolectric.dependency.repo.url", mirror)
        }
    }
}

pluginManagement {
    repositories {
        fixtureRepositories()
        gradlePluginPortal()
    }
    resolutionStrategy.eachPlugin {
        if (requested.id.id.startsWith("me.tbsten.analysis.code.gen")) useVersion(acgVersion)
    }
}

dependencyResolutionManagement {
    // KGP が Node.js などの配布元をプロジェクトに足すため、リポジトリモードは既定（プロジェクト側も許す）にする
    repositories {
        fixtureRepositories()
    }
    versionCatalogs {
        create("libs") {
            from(files(libsCatalog))
        }
        create("acg") {
            version("acg", acgVersion)
            library("testProcessors-native", "me.tbsten.analysis.code.gen", "test-processors-native").versionRef("acg")
            library("testProcessors-ksp", "me.tbsten.analysis.code.gen", "test-processors-ksp").versionRef("acg")
        }
        // 実用 Processor のサンプル（test/fixtures/real-world、ADR-037）。元の Processor・その実行時ライブラリ・Native 書き直し版
        create("rw") {
            version("acg", acgVersion)
            version("cream", processorVersion("CRM"))
            version("moshi", processorVersion("MSH"))
            version("koin", processorVersion("KOI"))
            version("kotlinInject", processorVersion("KIN"))
            version("dagger", processorVersion("DAG"))
            version("room", processorVersion("ROM"))
            version("room3", processorVersion("RMT"))
            library("cream-runtime", "me.tbsten.cream", "cream-runtime").versionRef("cream")
            library("cream-ksp", "me.tbsten.cream", "cream-ksp").versionRef("cream")
            library("cream-native", "me.tbsten.analysis.code.gen", "real-world-ports-cream").versionRef("acg")
            library("moshi-native", "me.tbsten.analysis.code.gen", "real-world-ports-moshi").versionRef("acg")
            library("moshi-runtime", "com.squareup.moshi", "moshi").versionRef("moshi")
            library("moshi-kotlin", "com.squareup.moshi", "moshi-kotlin").versionRef("moshi")
            library("moshi-codegen", "com.squareup.moshi", "moshi-kotlin-codegen").versionRef("moshi")
            library("koin-native", "me.tbsten.analysis.code.gen", "real-world-ports-koin").versionRef("acg")
            library("koin-annotations", "io.insert-koin", "koin-annotations").versionRef("koin")
            library("koin-compiler", "io.insert-koin", "koin-ksp-compiler").versionRef("koin")
            // koin-ksp-compiler 2.3.1 の pom が依存する koin-core の版。Processor ではないので processors.toml には持たない
            library("koin-core", "io.insert-koin", "koin-core").version("4.1.0")
            // @KoinViewModel の生成コードが使う（KOIN_USE_COMPOSE_VIEWMODEL。カタログの KOI-O-0006、ADR-167）。androidx.lifecycle の ViewModel も連れてくる
            library("koin-core-viewmodel", "io.insert-koin", "koin-core-viewmodel").version("4.1.0")
            library("kotlinInject-native", "me.tbsten.analysis.code.gen", "real-world-ports-kotlin-inject").versionRef("acg")
            library("kotlinInject-runtime", "me.tatarka.inject", "kotlin-inject-runtime").versionRef("kotlinInject")
            // KMP では @KmpComponentCreate を持つ kotlin-inject-runtime-kmp を使う（RW-KIN-B4）
            library("kotlinInject-runtimeKmp", "me.tatarka.inject", "kotlin-inject-runtime-kmp").versionRef("kotlinInject")
            library("kotlinInject-compiler", "me.tatarka.inject", "kotlin-inject-compiler-ksp").versionRef("kotlinInject")
            library("dagger-native", "me.tbsten.analysis.code.gen", "real-world-ports-dagger").versionRef("acg")
            library("dagger-runtime", "com.google.dagger", "dagger").versionRef("dagger")
            library("dagger-compiler", "com.google.dagger", "dagger-compiler").versionRef("dagger")
            // Hilt（Dagger と同じ版。RW-DAG-B2・B3）。Hilt の Gradle plugin は Android アプリの Application を書き換える
            library("hilt-android", "com.google.dagger", "hilt-android").versionRef("dagger")
            library("hilt-compiler", "com.google.dagger", "hilt-android-compiler").versionRef("dagger")
            plugin("hilt", "com.google.dagger.hilt.android").versionRef("dagger")
            library("room-runtime", "androidx.room", "room-runtime").versionRef("room")
            library("room-compiler", "androidx.room", "room-compiler").versionRef("room")
            // Room 3（RW-RMT、ADR-161）。group は androidx.room3、artifact は room3-*。KSP 専用
            library("room3-runtime", "androidx.room3", "room3-runtime").versionRef("room3")
            library("room3-compiler", "androidx.room3", "room3-compiler").versionRef("room3")
            // KMP の Room（RW-ROM-B3）。JVM では同梱の SQLite ドライバーを使い、DAO は suspend なのでコルーチンも要る
            library("sqlite-bundled", "androidx.sqlite", "sqlite-bundled").version("2.6.2")
            library("coroutines-core", "org.jetbrains.kotlinx", "kotlinx-coroutines-core").version("1.10.2")
            // Room の DAO を instrumented ではなく JVM で動かす Robolectric（Processor ではないので processors.toml には持たない）
            library("junit", "junit", "junit").version("4.13.2")
            // Moshi 自身のテスト（RW-MSH-B3、ADR-100）が使う。版は上流（Moshi 1.15.2 の gradle/libs.versions.toml）と同じ
            library("assertj", "org.assertj", "assertj-core").version("3.11.1")
            library("truth", "com.google.truth", "truth").version("1.1.3")
            library("robolectric", "org.robolectric", "robolectric").version("4.16")
            library("androidx-test-core", "androidx.test", "core").version("1.6.1")
        }
    }
}

val engineBuildFile: String? =
    when (engine) {
        "ksp" -> "build.ksp.gradle.kts"
        "bridge" -> "build.bridge.gradle.kts"
        else -> null
    }
if (engineBuildFile != null) {
    gradle.settingsEvaluated {
        fun ProjectDescriptor.useEngineBuildFile() {
            // 既定のビルドスクリプトを持つプロジェクトだけ差し替える。差し替え先が無いのは書き忘れなので止める
            if (File(projectDir, "build.gradle.kts").isFile) {
                check(File(projectDir, engineBuildFile).isFile) {
                    "acg.fixture.engine=$engine には ${projectDir.name}/$engineBuildFile が要る（ADR-027・037）"
                }
                buildFileName = engineBuildFile
            }
            children.forEach { it.useEngineBuildFile() }
        }
        rootProject.useEngineBuildFile()
    }
}
