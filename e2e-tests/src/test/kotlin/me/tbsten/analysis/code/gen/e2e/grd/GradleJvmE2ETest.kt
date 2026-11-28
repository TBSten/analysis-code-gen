package me.tbsten.analysis.code.gen.e2e.grd

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import me.tbsten.analysis.code.gen.e2e.support.Fixture
import me.tbsten.analysis.code.gen.e2e.support.emptyProject
import me.tbsten.analysis.code.gen.e2e.support.fixtureProject
import me.tbsten.analysis.code.gen.e2e.support.plannedTasks
import me.tbsten.analysis.code.gen.e2e.support.processorModule
import me.tbsten.analysis.code.gen.e2e.support.readProbe
import me.tbsten.analysis.code.gen.testfoundation.CaseOs
import me.tbsten.analysis.code.gen.testfoundation.E2ESpec
import me.tbsten.analysis.code.gen.testfoundation.Milestone
import me.tbsten.analysis.code.gen.testfoundation.PendingCase
import org.gradle.testkit.runner.TaskOutcome

private val M1 = PendingCase(Milestone.M1)
private val M2 = PendingCase(Milestone.M2)

// 5.1 Gradle / KGP 統合（GRD）のうち JVM・Java・マルチモジュール・DSL・Worker のケース。Android は GradleAndroidE2ETest
class GradleJvmE2ETest : E2ESpec({
    case("GRD-01", "JVM 単一モジュールに plugin を適用すると analysisCodeGenMainSourceSet / analysisCodeGenTestSourceSet が登録され、生成物込みで build が成功する") {
        val p = fixtureProject(Fixture.JVM)
        p.build("tasks", "--all").output.let {
            it shouldContain "analysisCodeGenMainSourceSet"
            it shouldContain "analysisCodeGenTestSourceSet"
        }
        val result = p.build("build")
        result.task(":analysisCodeGenMainSourceSet")?.outcome shouldBe TaskOutcome.SUCCESS
        result.task(":analysisCodeGenTestSourceSet")?.outcome shouldBe TaskOutcome.SUCCESS
        result.task(":compileKotlin")?.outcome shouldBe TaskOutcome.SUCCESS
        result.task(":test")?.outcome shouldBe TaskOutcome.SUCCESS
    }

    case("GRD-02", "生成物が build/generated/analysisCodeGen/<SourceSet>/{kotlin,java,resources} に出力され、他のタスクと同じディレクトリに書かない") {
        val p = fixtureProject(Fixture.JVM)
        p.build("analysisCodeGenMainSourceSet")
        val main = p.generated("main")
        main.kotlin("fixture/jvm/UserMapper.kt").isFile shouldBe true
        main.java("fixture/jvm/ReportJava.java").isFile shouldBe true
        main.resources("META-INF/services/me.tbsten.analysis.code.gen.tp.TpResourceMarker").isFile shouldBe true
        // 出力ディレクトリを他のタスクと共有すると Gradle が overlapping outputs を警告する
        p.build("build", "--warning-mode=all").output shouldNotContain "overlapping outputs"
        p
            .file("build/generated/analysisCodeGen")
            .listFiles()!!
            .map { it.name }
            .sorted() shouldBe listOf("main", "test")
    }

    case("GRD-03", "Task Graph 上で compile タスクが analysisCodeGen タスクに依存し、自タスクの出力が自タスクの入力に入らない（循環なし）") {
        val p = fixtureProject(Fixture.JVM)
        val planned = p.plannedTasks("compileTestKotlin")
        planned.shouldContainInOrder(":analysisCodeGenMainSourceSet", ":compileKotlin")
        planned.shouldContainInOrder(":analysisCodeGenTestSourceSet", ":compileTestKotlin")
        // 2 回目は入力が変わらないので UP-TO-DATE（自分の出力が入力に入っていれば毎回動く）
        p.build("analysisCodeGenMainSourceSet")
        p.build("analysisCodeGenMainSourceSet").task(":analysisCodeGenMainSourceSet")?.outcome shouldBe TaskOutcome.UP_TO_DATE
    }

    case("GRD-04", "生成ディレクトリが IDE 向けのソースルートにも登録される（Tooling API で取得したモデルに含まれる）") {
        val p = fixtureProject(Fixture.JVM)
        val connector =
            org.gradle.tooling.GradleConnector
                .newConnector()
                .forProjectDirectory(p.dir)
        connector.connect().use { connection ->
            val idea =
                connection
                    .model(org.gradle.tooling.model.idea.IdeaProject::class.java)
                    .withArguments("-Pacg.repoRoot=${me.tbsten.analysis.code.gen.e2e.support.E2EEnvironment.repoRoot}")
                    .get()
            val roots =
                idea.modules
                    .flatMap { m -> m.contentRoots.flatMap { r -> r.sourceDirectories.toList() } }
                    .map { it.directory.invariantSeparatorsPath }
            roots.any { it.endsWith("build/generated/analysisCodeGen/main/kotlin") } shouldBe true
            idea.modules
                .flatMap { m -> m.contentRoots.flatMap { r -> r.sourceDirectories.filter { d -> d.isGenerated } } }
                .any { it.directory.invariantSeparatorsPath.endsWith("build/generated/analysisCodeGen/main/kotlin") } shouldBe true
        }
    }

    case("GRD-05", "AA に渡すライブラリ集合が、その SourceSet / Compilation のコンパイルクラスパスと一致する") {
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it +
                        """

                        dependencies {
                            compileOnly("org.jetbrains:annotations:26.0.2")
                            runtimeOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                        }

                        tasks.register("printClasspaths") {
                            val task = tasks.named<me.tbsten.analysis.code.gen.gradle.AnalysisCodegenTask>("analysisCodeGenMainSourceSet")
                            val acg = task.flatMap { t -> provider { t.compileClasspath.files.map { f -> f.name }.sorted() } }
                            val compile = configurations.compileClasspath.map { c -> c.files.map { f -> f.name }.sorted() }
                            doLast {
                                println("ACG=" + acg.get().joinToString(","))
                                println("COMPILE=" + compile.get().joinToString(","))
                            }
                        }
                        """.trimIndent()
                }
            }
        val out = p.build("printClasspaths").output.lines()
        val acg = out.first { it.startsWith("ACG=") }.removePrefix("ACG=").split(',')
        val compile = out.first { it.startsWith("COMPILE=") }.removePrefix("COMPILE=").split(',')
        acg shouldBe compile
        acg.any { it.startsWith("annotations-26") } shouldBe true
        acg.none { it.startsWith("kotlinx-coroutines-core") } shouldBe true
    }

    case("GRD-06", "languageVersion / apiVersion / opt-in / -X 言語機能フラグ / explicitApi が解析に反映される（context parameters を使うソースが解析エラーにならない）") {
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it +
                        """

                        kotlin {
                            explicitApi()
                            compilerOptions {
                                freeCompilerArgs.add("-Xcontext-parameters")
                                optIn.add("kotlin.ExperimentalStdlibApi")
                            }
                        }
                        """.trimIndent()
                }
                // explicitApi のため既存のソースは使わず、context parameters を使う最小のソースに入れ替える
                file("src/main/kotlin/fixture").deleteRecursively()
                file("src/test").deleteRecursively()
                // ⭐️ F-JVM のアノテーション宣言も explicitApi に合わせて public を書く（ADR-085）
                edit("src/main/kotlin/me/tbsten/analysis/code/gen/tp/TpAnnotations.kt") {
                    it
                        .replace(
                            Regex("(?m)^(annotation class|interface) "),
                            "public $1 ",
                        ).replace(Regex("\\(val "), "(public val ")
                        .replace(", val ", ", public val ")
                }
                write(
                    "src/main/kotlin/ctx/Ctx.kt",
                    """
                    package ctx

                    import me.tbsten.analysis.code.gen.tp.Mapped

                    public class Logger { public fun log(s: String): Unit = println(s) }

                    context(logger: Logger)
                    public fun hello(): Unit = logger.log("hi")

                    @Mapped
                    public data class Uses(public val hex: String = 1.toHexString())
                    """,
                )
            }
        val result = p.build("compileKotlin")
        result.output shouldNotContain "Unresolved reference"
        p.generated("main").kotlin("ctx/UsesMapper.kt").readText() shouldContain "\"hex\" to \"kotlin.String\""
    }

    case("GRD-07", "JDK Toolchain の指定（17 / 21）に従って JDK の API が解決される（17 指定時に 21 専用 API は未解決）") {
        fun project(jdk: Int) =
            emptyProject {
                write(
                    "build.gradle.kts",
                    """
                    plugins {
                        alias(libs.plugins.kotlin.jvm)
                        id("me.tbsten.analysis.code.gen")
                    }
                    kotlin { jvmToolchain($jdk) }
                    analysisCodeGen {
                        arg("tp.processors", "Defer")
                        sourceSets { main { processor(acg.testProcessors.native) } }
                    }
                    """,
                )
                // java.lang.MatchException は JDK 21 で追加された（17 には無い）
                write(
                    "src/main/kotlin/jdk/NeedsJdk21.kt",
                    """
                    package jdk
                    @me.tbsten.analysis.code.gen.tp.DeferUntil("java.lang.MatchException")
                    class NeedsJdk21
                    """,
                )
            }
        project(21).build("analysisCodeGenMainSourceSet").output shouldNotContain "NeedsJdk21"
        val p17 = project(17)
        val r17 = p17.buildAndFail("analysisCodeGenMainSourceSet")
        r17.output shouldContain "java.lang.MatchException"
        p17.generated("main").kotlin("jdk/NeedsJdk21Resolved.kt").isFile shouldBe false
    }

    case("GRD-08", "Kotlin + Java 混在で、Kotlin から参照する Java クラスが解析で解決される") {
        val p = fixtureProject(Fixture.JAVA)
        p.build("build")
        val mapper = p.generated("main").kotlin("fixture/java/HolderMapper.kt").readText()
        mapper shouldContain "\"person\" to \"fixture.java.JavaPerson\""
        mapper shouldContain "\"people\" to \"kotlin.collections.List<fixture.java.JavaPerson>\""
        // 手書きの Java クラスはラウンド 1 から解決できる（defer が残らない）
        p.generated("main").kotlin("fixture/java/NeedsJavaResolved.kt").isFile shouldBe true
    }

    case("GRD-09", "マルチモジュールで :app の Processor が :lib の公開宣言を解析できる") {
        val p = fixtureProject(Fixture.JVM_MULTI)
        p.build(":app:analysisCodeGenMainSourceSet")
        p.generated("main", "app").kotlin("fixture/multi/app/AppUserMapper.kt").readText() shouldContain
            "\"lib\" to \"fixture.multi.lib.LibUser\""
    }

    case("GRD-10", ":lib の生成物（コンパイル済み）が :app から参照できる") {
        val p = fixtureProject(Fixture.JVM_MULTI)
        val result = p.build(":app:build")
        result.task(":app:compileKotlin")?.outcome shouldBe TaskOutcome.SUCCESS
        // LibUserMapper（:lib の生成物）が :app のラウンド 1 で解決されている
        p.generated("main", "app").kotlin("fixture/multi/app/NeedsLibMapperResolved.kt").isFile shouldBe true
    }

    case("GRD-16", "JVM の test SourceSet 向けに別タスクが走り、main の生成物が test から見える") {
        val p =
            fixtureProject(Fixture.JVM) {
                write(
                    "src/test/kotlin/fixture/jvm/UsesMainGenerated.kt",
                    """
                    package fixture.jvm

                    import kotlin.test.Test
                    import kotlin.test.assertEquals

                    class UsesMainGenerated {
                        @Test fun mainMapperIsVisible() = assertEquals("alice", UserMapper.toMap(User(1, "alice"))["name"])
                    }
                    """,
                )
            }
        val result = p.build("test")
        result.task(":analysisCodeGenTestSourceSet")?.outcome shouldBe TaskOutcome.SUCCESS
        result.task(":test")?.outcome shouldBe TaskOutcome.SUCCESS
        // main の生成物を test の実行単位が作り直していない
        p.generated("test").kotlin("fixture/jvm/UserMapper.kt").isFile shouldBe false
    }

    case("GRD-17", "Processor を analysisCodeGen(...) 依存と SourceSet DSL の processor(...) のどちらで指定しても解決・実行される") {
        fun project(useDependencies: Boolean) =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    if (useDependencies) {
                        it.replace("main { processor(acg.testProcessors.native) }", "") +
                            "\n\ndependencies { analysisCodeGen(acg.testProcessors.native) }\n"
                    } else {
                        it
                    }
                }
            }
        val viaDsl = project(useDependencies = false).also { it.build("analysisCodeGenMainSourceSet") }
        val viaDeps = project(useDependencies = true).also { it.build("analysisCodeGenMainSourceSet") }
        viaDsl
            .generated("main")
            .files()
            .keys
            .shouldContain("kotlin/fixture/jvm/UserMapper.kt")
        viaDeps.generated("main").files() shouldBe viaDsl.generated("main").files()
    }

    case("GRD-18", "sourceSets.all / compilations.all の一括登録が効き、個別指定と重なったときの優先順位が ADR どおり") {
        // ADR-016: Processor は all と個別の和集合で、同じ座標は 1 回だけ。同じ実行単位で同じキーに違う値が 2 回なら設定エラー
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it.replace(
                        "sourceSets {",
                        """
                        sourceSets {
                            all { processor(acg.testProcessors.native) }
                        """.trimIndent(),
                    )
                }
            }
        val out = p.dir.resolve("probe.jsonl")
        p.edit("build.gradle.kts") {
            it.replace("\"Mapper,Registry,Chain,Body,Defer,Resource\"", "\"Mapper,Probe\"") +
                "\nanalysisCodeGen { arg(\"tp.probe.out\", \"${out.invariantSeparatorsPath}\") }\n"
        }
        p.build("analysisCodeGenMainSourceSet")
        // all と main の両方に同じ座標を書いても create は 1 回
        readProbe(out).count { it.event == "create" && it.unit == "main" } shouldBe 1

        val conflict =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it.replace(
                        "sourceSets {",
                        """
                        sourceSets {
                            all { arg("k", "a") }
                            main { arg("k", "b") }
                        """.trimIndent(),
                    )
                }
            }
        conflict.buildAndFail("analysisCodeGenMainSourceSet").output shouldContain "k"
    }

    case("GRD-19", "Processor オプションのグローバル指定と SourceSet スコープ指定が渡り、スコープ側が優先される") {
        val out =
            kotlin.io.path
                .createTempFile("probe", ".jsonl")
                .toFile()
                .apply { delete() }
        val p =
            fixtureProject(Fixture.JVM) {
                write(
                    "build.gradle.kts",
                    """
                    plugins {
                        alias(libs.plugins.kotlin.jvm)
                        id("me.tbsten.analysis.code.gen")
                    }
                    analysisCodeGen {
                        arg("tp.processors", "Probe")
                        arg("tp.probe.out", "${out.invariantSeparatorsPath}")
                        arg("global.only", "g")
                        arg("both", "global")
                        sourceSets {
                            main {
                                processor(acg.testProcessors.native)
                                arg("both", "scoped")
                            }
                        }
                    }
                    """,
                )
                file("src/test").deleteRecursively()
            }
        p.build("analysisCodeGenMainSourceSet")
        val options = readProbe(out).first { it.event == "create" }.options
        options["global.only"] shouldBe "g"
        options["both"] shouldBe "scoped"
    }

    case("GRD-20", "Processor が別バージョンの依存（例: Guava、kotlinx-serialization）を持っても、ビルドや AA と衝突しない（ClassLoader 分離）") {
        // Processor 側に古い Guava を、ビルドスクリプト側に新しい Guava を載せる。どちらも自分の版を見る
        val p =
            emptyProject(includes = listOf(":processor")) {
                processorModule(
                    "processor",
                    "p.GuavaProvider",
                    """
                    package p

                    import me.tbsten.analysis.code.gen.processor.*

                    class GuavaProvider : AnalysisCodegenProcessorProvider {
                        override fun create(environment: AnalysisCodegenProcessorEnvironment) =
                            object : AnalysisCodegenProcessor {
                                override fun process(context: AnalysisCodegenRoundContext) {
                                    if (context.round != 1) return
                                    // ⭐️ Processor の ClassLoader から見える Guava の版を、読み込んだ JAR の名前から出す（Guava の JAR は Implementation-Version を持たない。ADR-085）
                                    val jar = com.google.common.base.Strings::class.java.protectionDomain.codeSource.location.path.substringAfterLast('/')
                                    val version = jar.removePrefix("guava-").removeSuffix(".jar")
                                    context.codeGenerator.generateKotlin("gen", "GuavaVersion", Dependencies.all, "package gen\nconst val GUAVA = \"${'$'}version\"\n")
                                }
                            }
                    }
                    """,
                    dependencies = listOf("implementation(\"com.google.guava:guava:20.0\")"),
                )
                write(
                    "build.gradle.kts",
                    """
                    buildscript { dependencies { classpath("com.google.guava:guava:33.4.0-jre") } }
                    plugins {
                        alias(libs.plugins.kotlin.jvm)
                        id("me.tbsten.analysis.code.gen")
                    }
                    analysisCodeGen { sourceSets { main { processor(project(":processor")) } } }
                    tasks.register("printGuava") {
                        val jar = com.google.common.base.Strings::class.java.protectionDomain.codeSource.location.path.substringAfterLast('/')
                        val v = jar.removePrefix("guava-").removeSuffix(".jar")
                        doLast { println("BUILDSCRIPT_GUAVA=" + v) }
                    }
                    """,
                )
                write("src/main/kotlin/a/A.kt", "package a\nclass A")
            }
        val result = p.build("analysisCodeGenMainSourceSet", "printGuava")
        p.generated("main").kotlin("gen/GuavaVersion.kt").readText() shouldContain "\"20.0\""
        result.output shouldContain "BUILDSCRIPT_GUAVA=33.4.0-jre"
    }

    case("GRD-21", "AA / IntelliJ Platform がビルドスクリプトの classpath に載らない（Worker 側だけで読み込まれる）") {
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it +
                        """

                        tasks.register("probeBuildscriptClasspath") {
                            val loader = me.tbsten.analysis.code.gen.gradle.AnalysisCodegenPlugin::class.java.classLoader
                            val visible =
                                listOf(
                                    "org.jetbrains.kotlin.analysis.api.KaSession",
                                    "com.intellij.openapi.project.Project",
                                    "me.tbsten.analysis.code.gen.engine.AnalysisCodegenEngine",
                                ).filter { name -> runCatching { Class.forName(name, false, loader) }.isSuccess }
                            doLast { println("VISIBLE=" + visible.joinToString(",")) }
                        }
                        """.trimIndent()
                }
            }
        val result = p.build("probeBuildscriptClasspath", "analysisCodeGenMainSourceSet")
        result.output.lines().first { it.startsWith("VISIBLE=") } shouldBe "VISIBLE="
        result.task(":analysisCodeGenMainSourceSet")?.outcome shouldBe TaskOutcome.SUCCESS
    }

    case("GRD-22", "遅延設定: help だけを実行したとき analysisCodeGen タスクが realize されない") {
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it +
                        """

                        tasks.withType<me.tbsten.analysis.code.gen.gradle.AnalysisCodegenTask>().configureEach {
                            println("REALIZED " + name)
                        }
                        """.trimIndent()
                }
            }
        p.build("help").output shouldNotContain "REALIZED analysisCodeGen"
        p.build("analysisCodeGenMainSourceSet").output shouldContain "REALIZED analysisCodeGenMainSourceSet"
    }

    case("GRD-23", "同じモジュールで KSP と併用でき、タスクの循環が起きず、生成物の可視性が ADR で決めた規則どおり") {
        // 決め打ち（ADR-038）: KSP と analysisCodeGen は互いの生成物を入力にしない。どちらの生成物も compileKotlin からは見える
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") {
                    it
                        .replace("id(\"me.tbsten.analysis.code.gen\")", "id(\"me.tbsten.analysis.code.gen\")\n    alias(libs.plugins.ksp)")
                        // ⭐️ Registry だけを KSP に任せる。F-JVM の Main.kt は Chain・Defer・Resource の生成物も使うので、ほかは acg に残す（ADR-085）
                        .replace("\"Mapper,Registry,Chain,Body,Defer,Resource\"", "\"Mapper,Chain,Body,Defer,Resource\"") +
                        """

                        dependencies { ksp(acg.testProcessors.ksp) }
                        ksp { arg("tp.processors", "Registry") }
                        """.trimIndent()
                }
            }
        val planned = p.plannedTasks("compileKotlin")
        planned.shouldContainAll(":analysisCodeGenMainSourceSet", ":kspKotlin", ":compileKotlin")
        val result = p.build("build")
        result.task(":compileKotlin")?.outcome shouldBe TaskOutcome.SUCCESS
        p.generated("main").kotlin("fixture/jvm/UserMapper.kt").isFile shouldBe true
        p
            .generated("main")
            .files()
            .keys
            .none { it.contains("TpRegistry") } shouldBe true
        p.file("build/generated/ksp/main/kotlin/me/tbsten/analysis/code/gen/tp/generated/TpRegistry.kt").isFile shouldBe true
    }

    case("GRD-24", "対応表の最小と最新の Gradle でビルドが通る") {
        // 対応表（ADR-011・docs のインストール）: 最小 9.0、最新は wrapper の版
        for (gradle in listOf(
            "9.0.0",
            org.gradle.util.GradleVersion
                .current()
                .version,
        )) {
            val p = fixtureProject(Fixture.JVM) { gradleVersion = gradle }
            p.build("build").task(":analysisCodeGenMainSourceSet")?.outcome shouldBe TaskOutcome.SUCCESS
        }
    }

    case("GRD-25", "--parallel のマルチモジュールで同時実行しても結果が壊れない") {
        val serial = fixtureProject(Fixture.JVM_MULTI).also { it.build("build", "--no-parallel") }
        val parallel = fixtureProject(Fixture.JVM_MULTI).also { it.build("build", "--parallel", "--max-workers=4") }
        for (module in listOf("lib", "app")) {
            parallel.allGenerated(module) shouldBe serial.allGenerated(module)
        }
    }

    case("GRD-26", "Composite build（includeBuild）で開発中の Processor を使える") {
        val p =
            emptyProject {
                write(
                    "../my-processor/settings.gradle.kts",
                    """
                    pluginManagement { includeBuild("../build-support") }
                    plugins { id("acg.fixture-settings") }
                    rootProject.name = "my-processor"
                    """,
                )
                processorModule(
                    "../my-processor",
                    "p.HelloProvider",
                    """
                    package p
                    import me.tbsten.analysis.code.gen.processor.*
                    class HelloProvider : AnalysisCodegenProcessorProvider {
                        override fun create(environment: AnalysisCodegenProcessorEnvironment) =
                            object : AnalysisCodegenProcessor {
                                override fun process(context: AnalysisCodegenRoundContext) {
                                    if (context.round == 1) context.codeGenerator.generateKotlin("gen", "Hello", Dependencies.all, "package gen\nobject Hello")
                                }
                            }
                    }
                    """,
                )
                edit("settings.gradle.kts") { it + "\nincludeBuild(\"../my-processor\")\n" }
                write(
                    "build.gradle.kts",
                    """
                    plugins {
                        alias(libs.plugins.kotlin.jvm)
                        id("me.tbsten.analysis.code.gen")
                    }
                    analysisCodeGen { sourceSets { main { processor("example:my-processor:1.0") } } }
                    """,
                )
                write("src/main/kotlin/a/UsesHello.kt", "package a\nval h = gen.Hello")
            }
        val result = p.build("build")
        result.task(":my-processor:jar")?.outcome shouldBe TaskOutcome.SUCCESS
        p.generated("main").kotlin("gen/Hello.kt").isFile shouldBe true
    }

    case("GRD-27", "Processor を指定していない SourceSet ではタスクが実行されない（登録しないか NO-SOURCE）") {
        val p =
            fixtureProject(Fixture.JVM) {
                edit("build.gradle.kts") { it.replace("test { processor(acg.testProcessors.native) }", "") }
                // ⭐️ FixtureTest は test の Processor が作る TestOnlyMapper を参照するので、一緒に消す（ADR-074）
                delete("src/test/kotlin/fixture/jvm/FixtureTest.kt")
            }
        val result = p.build("build")
        result.task(":analysisCodeGenMainSourceSet")?.outcome shouldBe TaskOutcome.SUCCESS
        val testTask = result.task(":analysisCodeGenTestSourceSet")
        (testTask == null || testTask.outcome == TaskOutcome.NO_SOURCE) shouldBe true
        p.generated("test").root.exists() shouldBe false
    }

    case("GRD-28", "Kotlin plugin が無いプロジェクトに適用したら、原因が分かるエラーで失敗する") {
        val p =
            emptyProject {
                write("build.gradle.kts", "plugins { java\n id(\"me.tbsten.analysis.code.gen\") }")
            }
        val result = p.buildAndFail("help")
        result.output shouldContain "kotlin(\"jvm\")"
        result.output shouldContain "kotlin(\"multiplatform\")"
        result.output shouldNotContain "NotImplementedError"
    }

    case("GRD-29", "Worker のヒープ上限など実行設定を DSL で変えられ、反映される") {
        val p =
            emptyProject(includes = listOf(":processor")) {
                processorModule(
                    "processor",
                    "p.JvmInfoProvider",
                    """
                    package p
                    import me.tbsten.analysis.code.gen.processor.*
                    // Processor が動いている JVM の設定を生成物に書き出す
                    class JvmInfoProvider : AnalysisCodegenProcessorProvider {
                        override fun create(environment: AnalysisCodegenProcessorEnvironment) =
                            object : AnalysisCodegenProcessor {
                                override fun process(context: AnalysisCodegenRoundContext) {
                                    if (context.round != 1) return
                                    val max = Runtime.getRuntime().maxMemory()
                                    val marker = System.getProperty("acg.e2e.marker") ?: "none"
                                    context.codeGenerator.generateKotlin("gen", "JvmInfo", Dependencies.all, "package gen\nconst val MAX = ${'$'}{max}L\nconst val MARKER = \"${'$'}marker\"\n")
                                }
                            }
                    }
                    """,
                )
                write(
                    "build.gradle.kts",
                    """
                    plugins {
                        alias(libs.plugins.kotlin.jvm)
                        id("me.tbsten.analysis.code.gen")
                    }
                    analysisCodeGen {
                        sourceSets { main { processor(project(":processor")) } }
                        worker {
                            isolation = me.tbsten.analysis.code.gen.gradle.WorkerIsolation.Process
                            maxHeapSize = "777m"
                            jvmArgs.add("-Dacg.e2e.marker=grd29")
                        }
                    }
                    """,
                )
                write("src/main/kotlin/a/A.kt", "package a\nclass A")
            }
        p.build("analysisCodeGenMainSourceSet")
        val info = p.generated("main").kotlin("gen/JvmInfo.kt").readText()
        info shouldContain "MARKER = \"grd29\""
        // maxMemory は -Xmx より少し小さくなるので上限と下限で見る
        val max = Regex("MAX = (\\d+)L").find(info)!!.groupValues[1].toLong()
        (max <= 777L * 1024 * 1024 && max > 512L * 1024 * 1024) shouldBe true
    }

    case("GRD-30", "Windows 上で F-JVM がビルドでき、生成物のパスと内容が Linux と一致する", os = CaseOs.Windows) {
        // Windows ランナーで実行し、Linux の CI が残した期待値（全生成物のパスと中身）と比べる（ADR-089）。Linux では流れない
        val p = fixtureProject(Fixture.JVM)
        p.build("build")
        val expectedDir =
            System.getProperty("acg.e2e.linuxGolden")?.let { java.io.File(it) } ?: error("Linux の生成物の場所 acg.e2e.linuxGolden が要る")
        val expected =
            expectedDir.walkTopDown().filter { it.isFile }.associate {
                it.relativeTo(expectedDir).invariantSeparatorsPath to
                    it.readText()
            }
        p.allGenerated().mapValues { it.value.replace("\r\n", "\n") } shouldBe expected
        p.allGenerated().values.none { it.contains("\r\n") } shouldBe true
    }
})
