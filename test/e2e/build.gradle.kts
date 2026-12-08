plugins {
    id("acg.tests")
}

// ACG-46: CLI-01〜03 は CLI をサブプロセスで流す（ADR-040）。CLI の実行に要る AA 一式は、CLI の配布形を決めるときにここへ足す
val acgCliRuntime: Configuration by configurations.creating

dependencies {
    testImplementation(project(":analysis-code-gen-testing"))
    testImplementation(gradleTestKit())
    testImplementation(project(":test-processors:ksp")) // ACG-46: TST の Processor（ADR-027）。ACG-45: BRG・BIN
    testImplementation(project(":pbt")) // ACG-46: PBT-03〜05（ADR-022）
    testImplementation(project(":differential")) // ACG-46: XD（ADR-023）
    // ACG-80: XD の N（Native 移植版、ADR-037）。Provider はクラス名で読む（NativeRunner）ので、型は見せず実行時だけ載せる
    testRuntimeOnly(project(":real-world-ports:cream"))
    testRuntimeOnly(project(":real-world-ports:moshi"))
    testRuntimeOnly(project(":real-world-ports:koin"))
    testImplementation(libs.kotlinpoet.ksp) // ACG-45: BRG-11
    // GCC-04（U）: ProjectBuilder で plugin を適用してタスクの入力を調べる。analysis-code-gen-gradle-plugin は AA に依存しない（ADR-012）
    testImplementation(project(":analysis-code-gen-gradle-plugin"))
    testImplementation(gradleApi())
    testImplementation(libs.kotlin.gradle.plugin)
    testImplementation(libs.kotlinx.serialization.json) // ACG-46: CLI のモデル JSON を書き換える
    acgCliRuntime(project(":analysis-code-gen-cli"))
    // TestEngine.AnalysisCodegen（BRG など）で AA Standalone を実際に動かす一式（ADR-060）。コンパイルには載せない
    testRuntimeOnly(libs.bundles.aa.runtime) { isTransitive = false }
}

// AA の *-for-ide と kotlin-compiler-embeddable は org.jetbrains.kotlin.cli.* を同じ名前で持つ。エンジンが for-ide 側を読むよう、
// AA の一式を実行時クラスパスの先頭に置く（ADR-060）。KSP2 経路（kct）は testing が別の ClassLoader で動かす（ADR-065）
val aaRuntimeFirst: Configuration by configurations.creating {
    isTransitive = false
}
dependencies { aaRuntimeFirst(libs.bundles.aa.runtime) }

// KSP2 の実装（com.google.devtools.ksp.impl.* など）は、テストの app classpath には置かず、分けた ClassLoader にだけ渡す（ADR-086）。
// app classpath にあると、Bridge で「KSP の内部実装に依存する Processor」を動かす BIN-03 で Class.forName が成功してしまい、診断を確かめられない
val ksp2Impl: Configuration by configurations.creating { isTransitive = false }
dependencies { ksp2Impl(libs.ksp.aa.embeddable) }
configurations.testRuntimeClasspath { exclude(group = "com.google.devtools.ksp", module = "symbol-processing-aa-embeddable") }

/** 分けた ClassLoader にだけ載せる jar（`acg.testing.ksp2ImplClasspath`）を渡す。構成キャッシュに載るよう、スクリプトを参照しないクラスにする。 */
class Ksp2ImplArgument(
    @get:Classpath val classpath: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Dacg.testing.ksp2ImplClasspath=${classpath.asPath}")
}

// ADR-121: Maven Central のミラーがあるとき、TestKit の Gradle user home の init.d に init script を置き、
// フィクスチャが includeBuild する build-support・上流の buildscript・docs の依存まで、すべてのビルドでミラーを先に見る。
// -P の acg.mavenMirror は included build に届かないので、取得元を足す側（フィクスチャの settings）だけでは 429 を防げなかった
val acgMavenMirror: String? = providers.gradleProperty("acg.mavenMirror").orNull?.takeIf { it.isNotBlank() }
val testKitHome: Provider<Directory> = layout.buildDirectory.dir("testkit-home")
val prepareTestKitHome =
    tasks.register<Copy>("prepareTestKitHome") {
        from(rootProject.layout.projectDirectory.file("gradle/init/acg-maven-mirror.init.gradle"))
        into(testKitHome.map { it.dir("init.d") })
    }

// ADR-150: e2e の daemon は、プロジェクトごとに Kotlin の daemon（1 つ 0.7〜1.5GB）を起こし、既定では 2 時間も残す。shard 1 つで 5〜7 個が残り、
// runner の 16GB を使い切った（PR 171 の CI）。使い終わった Kotlin daemon は 60 秒で終わらせる。次のビルドが起こし直すだけで、結果は変わらない。
// Gradle のユーザーホームの systemProp.* は、プロジェクトの gradle.properties（フィクスチャの org.gradle.jvmargs）と別のキーなので両立する
val writeTestKitGradleProperties =
    tasks.register("writeTestKitGradleProperties") {
        val file = testKitHome.map { it.file("gradle.properties") }
        outputs.file(file)
        doLast {
            file.get().asFile.apply {
                parentFile.mkdirs()
                writeText("systemProp.kotlin.daemon.options=autoshutdownIdleSeconds=60\n")
            }
        }
    }

tasks.withType<Test>().configureEach {
    if (acgMavenMirror != null) {
        dependsOn(prepareTestKitHome, writeTestKitGradleProperties)
        systemProperty("org.gradle.testkit.dir", testKitHome.get().asFile.absolutePath)
        environment("ACG_MAVEN_MIRROR", acgMavenMirror)
    }
    // TestKit のビルドは plugin・エンジン・テスト用 Processor を build/fixture-repo から読む（ADR-027・060）
    dependsOn(":publishFixtureDeps")
    // F-* フィクスチャを複製して動かす補助（e2e.support、ADR-032）がリポジトリのルートを知るため
    systemProperty("acg.repoRoot", rootDir.absolutePath)
    // TestKit のフィクスチャが使う Kotlin（ADR-011）と Maven ミラー（クラウド環境向け、ADR-025）
    providers.gradleProperty("acg.kotlin").orNull?.let { systemProperty("acg.kotlin", it) }
    providers.gradleProperty("acg.mavenMirror").orNull?.let { systemProperty("acg.mavenMirror", it) }
    // GRD-30: Windows の job が、Linux の job が残した F-JVM の生成物（期待値）の場所を渡す（ADR-089）
    providers.gradleProperty("acg.e2e.linuxGolden").orNull?.let {
        inputs.property("acg.e2e.linuxGolden", it)
        systemProperty("acg.e2e.linuxGolden", it)
    }
    // ACG-46: CLI の実行時 classpath（ADR-040）
    jvmArgumentProviders += CliClasspathArgument(acgCliRuntime)
    // 毎時の XD（pbt-hourly.yml の job xd、ADR-131）は K（KSP2）のコンパイルを同じ JVM で何十回も流す。Test の既定の 512m では OOM になるので、
    // -Pacg.testMaxHeap=3g で広げる（verifyCatalog と同じ値）。PR の CI など指定しないときは既定のまま
    providers.gradleProperty("acg.testMaxHeap").orNull?.let { maxHeapSize = it }
    // GCC-04: ProjectBuilder が JDK 17 以降で Gradle の生成クラスを注入するのに要る
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    jvmArgumentProviders += Ksp2ImplArgument(ksp2Impl)
    // KSP の jar が app classpath に無いので、K の結果キャッシュのキー（differential）に使う KSP の版は渡す
    systemProperty("acg.ksp.version", libs.versions.ksp.get())
    classpath = aaRuntimeFirst + classpath
}

/** CLI の実行時 classpath を system property で渡す。構成キャッシュに載るよう、スクリプトを参照しないクラスにする。 */
class CliClasspathArgument(
    @get:Classpath val classpath: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Dacg.cli.classpath=${classpath.asPath}")
}

// ---- 実用 Processor とその実行時ライブラリ（ADR-037・ACG-68）
// XD-* とカタログの振り分け（verifyCatalog）は、元の Processor の KSP 版を jar から読み、利用者のコードは実行時ライブラリを classpath に足して
// コンパイルする。版は processors.toml（ADR-019）だけを正とし、ここでは読むだけにする
val processorVersions: Map<String, String> =
    rootDir
        .resolve("test/fixtures/processors/processors.toml")
        .readText()
        .split("[[processor]]")
        .drop(1)
        .associate { block ->
            fun value(key: String) =
                Regex("""(?m)^$key\s*=\s*"([^"]*)"""")
                    .find(block)
                    ?.groupValues
                    ?.get(1)
                    .orEmpty()
            value("id") to value("version")
        }

/** Processor 1 つの KSP 版の jar（[processor]）と、カタログの入力がコンパイルに使う実行時ライブラリ（[runtime]）。 */
class RealProcessorArtifacts(
    val processor: List<String>,
    val runtime: List<String> = emptyList(),
)

fun v(id: String) = processorVersions.getValue(id)

// koin-core は koin-ksp-compiler 2.3.1 の pom の版（fixtures の acg.fixture-settings と同じ）。
val realProcessorArtifacts: Map<String, RealProcessorArtifacts> =
    mapOf(
        "CRM" to
            RealProcessorArtifacts(
                listOf("me.tbsten.cream:cream-ksp:${v("CRM")}"),
                listOf("me.tbsten.cream:cream-runtime:${v("CRM")}"),
            ),
        "MSH" to
            RealProcessorArtifacts(
                listOf("com.squareup.moshi:moshi-kotlin-codegen:${v("MSH")}"),
                listOf("com.squareup.moshi:moshi:${v("MSH")}"),
            ),
        "KOI" to
            RealProcessorArtifacts(
                listOf("io.insert-koin:koin-ksp-compiler:${v("KOI")}"),
                listOf(
                    "io.insert-koin:koin-annotations:${v("KOI")}",
                    "io.insert-koin:koin-core:4.1.0",
                    // @KoinViewModel（KOIN_USE_COMPOSE_VIEWMODEL）と、Koin のサンプルが使う jakarta.inject・javax.inject（ADR-167）
                    "io.insert-koin:koin-core-viewmodel:4.1.0",
                    "jakarta.inject:jakarta.inject-api:2.0.1",
                    "javax.inject:javax.inject:1",
                ),
            ),
        // KIN・DAG・ROM の専用パターン（CB-2、ADR-162）がコンパイルに使う実行時ライブラリ。javax.inject は kotlin-inject の enableJavaxAnnotations 用
        "KIN" to
            RealProcessorArtifacts(
                listOf("me.tatarka.inject:kotlin-inject-compiler-ksp:${v("KIN")}"),
                listOf("me.tatarka.inject:kotlin-inject-runtime-kmp:${v("KIN")}", "javax.inject:javax.inject:1"),
            ),
        "DAG" to
            RealProcessorArtifacts(
                listOf("com.google.dagger:dagger-compiler:${v("DAG")}"),
                listOf("com.google.dagger:dagger:${v("DAG")}"),
            ),
        "ROM" to
            RealProcessorArtifacts(
                listOf("androidx.room:room-compiler:${v("ROM")}"),
                listOf("androidx.room:room-runtime:${v("ROM")}"),
            ),
    )

/** JVM の実行時の属性（KMP のライブラリから JVM の variant を選ぶため）を testRuntimeClasspath から写した、解決専用の構成。 */
fun jvmResolvable(name: String): Configuration =
    configurations.create(name) {
        isCanBeConsumed = false
        isCanBeResolved = true
        val source = configurations.testRuntimeClasspath.get().attributes
        attributes {
            source.keySet().forEach { key ->
                @Suppress("UNCHECKED_CAST")
                attribute(key as Attribute<Any>, source.getAttribute(key)!!)
            }
        }
    }

val realProcessorClasspaths: Map<String, Pair<Configuration, Configuration>> =
    realProcessorArtifacts.mapValues { (id, artifacts) ->
        val processor =
            jvmResolvable("acgRealProcessor$id").apply {
                // KSP の API と Kotlin の標準ライブラリはテストの JVM のものを使う（親の ClassLoader から読む）
                exclude(group = "com.google.devtools.ksp")
                exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
            }
        val runtime =
            jvmResolvable("acgCatalogRuntime$id").apply {
                // ⭐️ Kotlin の標準ライブラリは、コンパイルする Kotlin の版のものを使う（ADR-134）。
                // cream-runtime が 2.2.20 を連れてくると、組に CRM を含む入力だけ `kotlin.time.Instant` が実験的になり、K のビルドが落ちた（MSH-R-0032）
                exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
            }
        artifacts.processor.forEach { dependencies.add(processor.name, it) }
        artifacts.runtime.forEach { dependencies.add(runtime.name, it) }
        processor to runtime
    }

/** `acg.realProcessors.<ID>`（Processor の jar）と `acg.catalogClasspath.<ID>`（実行時ライブラリ）を渡す。 */
class RealProcessorArguments(
    @get:Input val id: String,
    @get:Classpath val processor: FileCollection,
    @get:Classpath val runtime: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf("-Dacg.realProcessors.$id=${processor.asPath}", "-Dacg.catalogClasspath.$id=${runtime.asPath}")
}

val realProcessorArguments = realProcessorClasspaths.map { (id, c) -> RealProcessorArguments(id, c.first, c.second) }

tasks.withType<Test>().configureEach { jvmArgumentProviders += realProcessorArguments }

// カタログの全パターンを K（KSP2）で動かして EXPECT と比べ、結果を TSV に書く（ACG-68、ADR-072）。
// 書いた TSV は `python3 test/quality/catalog/scripts/catalog.py apply-k <TSV>` で各パターンの STATUS に反映する。
// 引数: -Pacg.catalog.shard=<i>/<n>（分けて並列に動かす）、-Pacg.catalog.ids=<ID,ID>（一部だけ）、-Pacg.catalog.out=<TSV>、-Pacg.catalog.verbose=true
tasks.register<JavaExec>("verifyCatalog") {
    group = "verification"
    description = "入力パターンカタログを KSP2 で動かして verified / rejected に振り分ける（ADR-020 の 6 項）"
    dependsOn("testClasses")
    val sourceSets = project.extensions.getByType<SourceSetContainer>()
    classpath = aaRuntimeFirst + sourceSets["test"].runtimeClasspath
    mainClass.set("me.tbsten.analysis.code.gen.e2e.xd.CatalogVerifySupportKt")
    systemProperty("acg.repoRoot", rootDir.absolutePath)
    jvmArgumentProviders += realProcessorArguments
    maxHeapSize = "3g"
    // Test タスクと同じ: K の結果キャッシュのキーに使う KSP の版、JDK 17 以降で Gradle の生成クラスを注入する --add-opens、KSP2 実装の ClassLoader（ADR-065・086）
    systemProperty("acg.ksp.version", libs.versions.ksp.get())
    jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED")
    jvmArgumentProviders += Ksp2ImplArgument(ksp2Impl)
    // main 以外の SourceSet を持つパターン（KMP の配置、Room など）は Gradle フィクスチャ（TestKit）で K に実際にビルドさせる（ADR-167）。
    // Test タスクと同じに、フィクスチャの依存（publishFixtureDeps）・Maven ミラー・Kotlin の版を渡す
    dependsOn(":publishFixtureDeps")
    if (acgMavenMirror != null) {
        dependsOn(prepareTestKitHome, writeTestKitGradleProperties)
        systemProperty("org.gradle.testkit.dir", testKitHome.get().asFile.absolutePath)
        environment("ACG_MAVEN_MIRROR", acgMavenMirror)
    }
    providers.gradleProperty("acg.kotlin").orNull?.let { systemProperty("acg.kotlin", it) }
    providers.gradleProperty("acg.mavenMirror").orNull?.let { systemProperty("acg.mavenMirror", it) }
    // -Pacg.catalog.verbose=true で K の診断をすべて出す（rejected の原因を調べるとき）
    providers.gradleProperty("acg.catalog.verbose").orNull?.let { systemProperty("acg.catalog.verbose", it) }
    val shard = providers.gradleProperty("acg.catalog.shard").orElse("0/1")
    val ids = providers.gradleProperty("acg.catalog.ids").orElse("")
    val out =
        providers
            .gradleProperty(
                "acg.catalog.out",
            ).orElse(layout.buildDirectory.file("acg/catalog-k.tsv").map { it.asFile.absolutePath })
    argumentProviders += CommandLineArgumentProvider { listOf(shard.get(), ids.get(), out.get()) }
}
