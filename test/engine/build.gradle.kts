// エンジン内部（analysis-code-gen-analysis-engine・analysis-code-gen-processing-engine・
// analysis-code-gen-incremental-engine の @InternalAnalysisCodegenApi）や
// AA の型に触れる I / U のケースを置く（ADR-034）。e2e-tests は AA なしでコンパイルできるままにする。
// パッケージは観点ごとに分ける（me.tbsten.analysis.code.gen.enginetests.<観点>）。support パッケージは ACG-44 が持つ
// AA のリポジトリにクラウドの Agent 環境から届かないため、このモジュールの判定は CI に任せる
plugins {
    id("acg.tests")
    // AA の型（KtFile・KaType など）をテストから直接使う（ADR-038）
    id("acg.analysis-api")
}

dependencies {
    testImplementation(project(":analysis-code-gen-testing"))
    testImplementation(project(":pbt"))
    testImplementation(project(":analysis-code-gen-project-model"))
    testImplementation(project(":analysis-code-gen-processor-api"))
    testImplementation(project(":analysis-code-gen-analysis-engine"))
    testImplementation(project(":analysis-code-gen-processing-engine"))
    testImplementation(project(":analysis-code-gen-incremental-engine"))
    testImplementation(project(":analysis-code-gen-ksp-bridge-api"))
    testImplementation(project(":analysis-code-gen-ksp-bridge"))
    testImplementation(libs.ksp.api)
    // KMP-23: Gradle plugin のタスク名・出力先の命名（ADR-016）
    testImplementation(project(":analysis-code-gen-gradle-plugin"))
    // AA Standalone を実際に動かす一式（ADR-060）。Worker に載せる一覧と同じ bundle を使う
    testRuntimeOnly(libs.bundles.aa.runtime) { isTransitive = false }
}

kotlin {
    compilerOptions {
        // AA の実験的 API（expect / actual の対応など）をテストから使う
        optIn.add("org.jetbrains.kotlin.analysis.api.KaExperimentalApi")
    }
}

// AA の *-for-ide と kct の kotlin-compiler-embeddable は org.jetbrains.kotlin.cli.* を同じ名前で持つ。
// 解析環境（テストから AA の型を直接使う）が for-ide 側を読むよう、AA の一式を実行時クラスパスの先頭に置く（ADR-060）
val aaRuntimeFirst: Configuration by configurations.creating {
    isTransitive = false
}
dependencies { aaRuntimeFirst(libs.bundles.aa.runtime) }
tasks.withType<Test>().configureEach {
    classpath = aaRuntimeFirst + classpath
}

// ---- XD-05・XD-10 が使う実用 Processor の jar と Native 移植版（ADR-037・ADR-099）
// 版は processors.toml（ADR-019）だけを正とする（e2e-tests と同じ読み方）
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

// 移植版が必須の Processor（NativePort.REQUIRED）の KSP 版の jar と、カタログの入力がコンパイルに使う実行時ライブラリ
val realProcessorArtifacts: Map<String, Pair<List<String>, List<String>>> =
    mapOf(
        "CRM" to (
            listOf("me.tbsten.cream:cream-ksp:${processorVersions.getValue("CRM")}") to
                listOf("me.tbsten.cream:cream-runtime:${processorVersions.getValue("CRM")}")
        ),
        "MSH" to (
            listOf("com.squareup.moshi:moshi-kotlin-codegen:${processorVersions.getValue("MSH")}") to
                listOf("com.squareup.moshi:moshi:${processorVersions.getValue("MSH")}")
        ),
        "KOI" to (
            listOf("io.insert-koin:koin-ksp-compiler:${processorVersions.getValue("KOI")}") to
                listOf("io.insert-koin:koin-annotations:${processorVersions.getValue("KOI")}", "io.insert-koin:koin-core:4.1.0")
        ),
    )

val realProcessorClasspaths: Map<String, Pair<Configuration, Configuration>> =
    realProcessorArtifacts.mapValues { (id, artifacts) ->
        val processor =
            jvmResolvable("acgRealProcessor$id").apply {
                // KSP の API と Kotlin の標準ライブラリはテストの JVM のものを使う（親の ClassLoader から読む）
                exclude(group = "com.google.devtools.ksp")
                exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
            }
        val runtime = jvmResolvable("acgCatalogRuntime$id")
        artifacts.first.forEach { dependencies.add(processor.name, it) }
        artifacts.second.forEach { dependencies.add(runtime.name, it) }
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

// Native 移植版は、テストの classpath には載せず、この構成から読む別の ClassLoader に載せる。
// 移植版の jar は META-INF/services で Provider を登録するので、classpath にあるとエンジンが自動で読み、
// HYB・MIX の「Processor を指定したものだけが動く」が崩れる（ACG-80）
val acgNativePorts: Configuration = jvmResolvable("acgNativePorts")
dependencies {
    acgNativePorts(project(":real-world-ports:cream"))
    acgNativePorts(project(":real-world-ports:moshi"))
    acgNativePorts(project(":real-world-ports:koin"))
}

/** `acg.nativePorts`（Native 移植版の jar と、その実行時の依存）を渡す。 */
class NativePortsArgument(
    @get:Classpath val classpath: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Dacg.nativePorts=${classpath.asPath}")
}

tasks.withType<Test>().configureEach {
    jvmArgumentProviders += realProcessorClasspaths.map { (id, c) -> RealProcessorArguments(id, c.first, c.second) }
    jvmArgumentProviders += NativePortsArgument(acgNativePorts)
}
