@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.api

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import me.tbsten.analysis.code.gen.engine.AnalysisCodegenEngine
import me.tbsten.analysis.code.gen.enginetests.support.EngineProject
import me.tbsten.analysis.code.gen.enginetests.support.EngineSourceSet
import me.tbsten.analysis.code.gen.enginetests.support.KSP_SERVICE
import me.tbsten.analysis.code.gen.enginetests.support.NATIVE_SERVICE
import me.tbsten.analysis.code.gen.enginetests.support.generateOnceProvider
import me.tbsten.analysis.code.gen.enginetests.support.names
import me.tbsten.analysis.code.gen.enginetests.support.processorProvider
import me.tbsten.analysis.code.gen.enginetests.support.runNative
import me.tbsten.analysis.code.gen.enginetests.support.serviceJar
import me.tbsten.analysis.code.gen.model.PlatformKind
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessor
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorProvider
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.processor.Dependencies
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import me.tbsten.analysis.code.gen.testfoundation.Milestone
import me.tbsten.analysis.code.gen.testfoundation.PendingCase
import me.tbsten.analysis.code.gen.testfoundation.UnitSpec
import me.tbsten.analysis.code.gen.testing.CodegenDiagnostic
import org.jetbrains.kotlin.platform.jvm.isJvm
import java.io.File

private val M2 = PendingCase(Milestone.M2)

/** serviceJar の META-INF/services に書いて ServiceLoader で探させる Provider（API-01）。 */
class ServiceLoadedProvider : AnalysisCodegenProcessorProvider by generateOnceProvider(
    "svc",
    "FromServiceLoader",
    "package svc\nobject FromServiceLoader",
)

// 5.3 Native Processor API（API）のうち I のケース。エンジンを同じプロセスで動かし、Processor が見たものを記録して確かめる
class NativeApiIntegrationTest : IntegrationSpec({
    case("API-01", "ServiceLoader で AnalysisCodegenProcessorProvider が見つかり、Processor が生成される") {
        // Processor の JAR（component）の META-INF/services にだけ書いた Provider を、エンジンが ServiceLoader で探す
        val jar = serviceJar(mapOf(NATIVE_SERVICE to listOf(ServiceLoadedProvider::class.java.name)))
        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                processorJar(jar)
            }
        result.isSuccess shouldBe true
        result.generatedFile("FromServiceLoader.kt") shouldContain "object FromServiceLoader"
    }

    case("API-02", "複数の Processor が同じラウンドで全部実行される") {
        val calls = mutableListOf<Pair<String, Int>>()
        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                listOf("p1", "p2", "p3").forEach { name -> native(processorProvider { calls += name to it.round }) }
            }
        result.isSuccess shouldBe true
        calls.filter { it.second == 1 }.map { it.first }.sorted() shouldBe listOf("p1", "p2", "p3")
    }

    case("API-03", "オプションが Provider と RoundContext に渡る") {
        var fromEnv: Map<String, String>? = null
        var fromRound: Map<String, String>? = null
        runNative {
            kotlin("a/A.kt", "package a\nclass A")
            options["k1"] = "v1"
            options["k2"] = "v2"
            options["analysisCodeGen.internal.shuffleSeed"] = "1"
            native(processorProvider(onCreate = { fromEnv = it.options }) { fromRound = it.options })
        }
        fromEnv shouldBe mapOf("k1" to "v1", "k2" to "v2")
        // 予約キー（analysisCodeGen.）は Processor に渡らない（ADR-013）
        fromRound shouldBe fromEnv
    }

    case("API-05", "CodeGenerator で Kotlin・Java・リソース（META-INF/services など）を生成でき、パッケージとパスが一致する") {
        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(
                    processorProvider { ctx ->
                        if (ctx.round != 1) return@processorProvider
                        val deps = Dependencies.aggregating(ctx.allFiles)
                        ctx.codeGenerator.generateKotlin("x.y", "K", deps, "package x.y\nobject K")
                        ctx.codeGenerator.generateJava("x.y", "J", deps, "package x.y;\npublic class J {}")
                        ctx.codeGenerator.generateResource("META-INF/services/x.y.Svc", deps, "x.y.Impl\n".toByteArray())
                    },
                )
            }
        result.isSuccess shouldBe true
        result.generatedFiles.keys shouldBe setOf("java/x/y/J.java", "kotlin/x/y/K.kt", "resources/META-INF/services/x.y.Svc")
        result.generatedFiles.getValue("resources/META-INF/services/x.y.Svc") shouldBe "x.y.Impl\n"
        result.loadClass("x.y.J").simpleName shouldBe "J"
    }

    case("API-07", "RoundContext の round / allFiles / newFiles / changedFiles が定義どおりの集合になる") {
        data class Seen(val round: Int, val all: List<String>, val new: List<String>, val changed: List<String>, val removed: Set<String>)
        val seen = mutableListOf<Seen>()
        runNative {
            kotlin("a/B.kt", "package a\nclass B")
            kotlin("a/A.kt", "package a\nclass A")
            native(
                processorProvider { ctx ->
                    seen += Seen(ctx.round, ctx.allFiles.names, ctx.newFiles.names, ctx.changedFiles.names, ctx.removedFilePaths)
                    if (ctx.round == 1) ctx.codeGenerator.generateKotlin("a", "Gen", Dependencies.all, "package a\nclass Gen")
                },
            )
        }
        // 全件ビルド: ラウンド 1 の newFiles = allFiles、changed / removed は空。どれもパスの辞書順
        seen[0] shouldBe Seen(1, listOf("A.kt", "B.kt"), listOf("A.kt", "B.kt"), emptyList(), emptySet())
        // ラウンド 2: allFiles に前のラウンドの生成物が入り、newFiles はその生成物だけ
        seen[1] shouldBe Seen(2, listOf("A.kt", "B.kt", "Gen.kt"), listOf("Gen.kt"), emptyList(), emptySet())
        seen.size shouldBe 2
    }

    case("API-08", "SourceSetContext の name / platform / ownFiles / visibleFiles / dependencies / module が正しい") {
        data class Seen(
            val name: String,
            val jvm: Boolean,
            val own: List<String>,
            val visible: List<String>,
            val deps: List<String>,
            val module: String,
        )
        val seen = mutableListOf<Seen>()
        runNative {
            sourceSet("commonMain") { kotlin("c/C.kt", "package c\nclass C") }
            sourceSet("jvmMain") {
                dependsOn += "commonMain"
                kotlin("j/J.kt", "package j\nclass J")
            }
            native(
                processorProvider { ctx ->
                    val ss = ctx.sourceSet
                    if (ss.name == "jvmMain") {
                        seen +=
                            Seen(
                                ss.name,
                                ss.platform.isJvm(),
                                ss.ownFiles.names,
                                ss.visibleFiles.names,
                                ss.dependencies.map { it.name },
                                ss.module.name,
                            )
                    }
                },
            )
        }
        seen.first() shouldBe Seen("jvmMain", true, listOf("J.kt"), listOf("C.kt", "J.kt"), listOf("commonMain"), "jvmMain")
    }

    case("API-09", "finish() は全ラウンド後に 1 回だけ、onError() はエラー時だけ呼ばれる") {
        val okEvents = mutableListOf<String>()
        runNative {
            kotlin("a/A.kt", "package a\nclass A")
            native(
                processorProvider(onFinish = { okEvents += "finish" }, onError = { okEvents += "onError" }) { ctx ->
                    okEvents += "process${ctx.round}"
                    if (ctx.round == 1) ctx.codeGenerator.generateKotlin("a", "G", Dependencies.all, "package a\nclass G")
                },
            )
        }.isSuccess shouldBe true
        okEvents shouldBe listOf("process1", "process2", "finish")

        val errorEvents = mutableListOf<String>()
        runNative {
            kotlin("a/A.kt", "package a\nclass A")
            native(
                processorProvider(onFinish = { errorEvents += "finish" }, onError = { errorEvents += "onError" }) { ctx ->
                    errorEvents += "process${ctx.round}"
                    ctx.logger.error("boom")
                },
            )
        }.isSuccess shouldBe false
        errorEvents shouldBe listOf("process1", "onError")
    }

    case("API-10", "Processor から解析環境を書き換える操作をすると、原因が分かる例外になる（Processor には読み取りだけを公開）") {
        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(
                    processorProvider { ctx ->
                        // PSI を書き換える（読み取りしか許さない）
                        val file = ctx.allFiles.single()
                        file.declarations.single().delete()
                    },
                )
            }
        result.isSuccess shouldBe false
        val message = result.errors.joinToString("\n") { it.message }
        message shouldContain "書き換え"
        message shouldContain "NativeApiIntegrationTest"
        result.generatedFiles.keys.shouldBeEmpty()
    }

    case("API-11", "Provider や Processor が例外を投げたら、Processor 名とスタックトレース付きでビルドが失敗する") {
        val fromProcess =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(ThrowingProvider())
            }
        fromProcess.isSuccess shouldBe false
        fromProcess.messages shouldContain ThrowingProvider::class.java.name
        fromProcess.messages shouldContain "IllegalStateException: from process"
        fromProcess.messages shouldContain "at ${ThrowingProvider::class.java.name}"

        val fromProvider =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(AnalysisCodegenProviderThatThrows())
            }
        fromProvider.isSuccess shouldBe false
        fromProvider.messages shouldContain AnalysisCodegenProviderThatThrows::class.java.name
        fromProvider.messages shouldContain "from create"
    }

    case("API-12", "Processor インスタンスが実行単位の間で同じもの（ラウンドごとに作り直されない）") {
        var creates = 0
        val instances = mutableSetOf<Int>()
        runNative {
            kotlin("a/A.kt", "package a\nclass A")
            native(
                AnalysisCodegenProcessorProvider {
                    creates++
                    object : AnalysisCodegenProcessor {
                        override fun process(context: AnalysisCodegenRoundContext) {
                            instances += System.identityHashCode(this)
                            if (context.round < 3) {
                                context.codeGenerator.generateKotlin(
                                    "a",
                                    "G${context.round}",
                                    Dependencies.all,
                                    "package a\nclass G${context.round}",
                                )
                            }
                        }
                    }
                },
            )
        }
        creates shouldBe 1
        instances.size shouldBe 1
    }

    case("API-14", "Native と KSP の Provider を両方含む JAR で、ADR で決めた規則どおりに片方だけ実行される（二重実行しない）") {
        // ADR-050: KSP の Provider しか無い component は Bridge を自動で有効にして KSP として動かす（plugin は 1 つ）。
        // ADR-017: 同じ component に Native の Provider があれば Native だけを使い、KSP の Provider は使わず info を出す
        val jar =
            serviceJar(
                mapOf(
                    NATIVE_SERVICE to listOf(DualNativeProvider::class.java.name),
                    KSP_SERVICE to listOf(DualKspProvider::class.java.name),
                ),
            )
        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                processorJar(jar)
            }
        result.isSuccess shouldBe true
        result.generatedFiles.keys shouldBe setOf("kotlin/dual/FromNative.kt")
        result.diagnostics.any { it.message.contains(DualKspProvider::class.java.name) } shouldBe true
    }

    // ---- ここから: 候補 CB-10（診断と CodeGenerator の観点別）。M は「任意」（ADR-169） ----

    case("API-16", "logger の warn・info・logging は出力されてもビルドは成功し、element を渡すとファイル名と行番号が付く") {
        val result =
            runNative {
                kotlin("a/A.kt", "package a\n\nclass A")
                native(
                    processorProvider { ctx ->
                        if (ctx.round != 1) return@processorProvider
                        val cls =
                            ctx.allFiles
                                .single()
                                .declarations
                                .single()
                        ctx.logger.warn("WARN-MARK", cls)
                        ctx.logger.info("INFO-MARK", cls)
                        ctx.logger.logging("LOGGING-MARK")
                        ctx.logger.warn("WARN-NO-ELEMENT")
                    },
                )
            }
        result.isSuccess shouldBe true
        result.errors.shouldBeEmpty()
        // 診断（severity と本文）に warn と info が載り、場所（ファイル名と行）は出力の行に付く（ADR-013、API-04 の E2E と同じ書式）
        result.warnings.map { it.message }.filter { it.endsWith("-MARK") || it.endsWith("-NO-ELEMENT") } shouldBe
            listOf("WARN-MARK", "WARN-NO-ELEMENT")
        result.diagnostics.any { it.severity == CodegenDiagnostic.Severity.Info && it.message == "INFO-MARK" } shouldBe true
        result.diagnostics.any { it.message == "LOGGING-MARK" && it.severity != CodegenDiagnostic.Severity.Error } shouldBe true
        val lines = result.messages.lines()
        lines.single { it.endsWith("WARN-MARK") }.let {
            it shouldStartWith "warning:"
            it shouldContain "A.kt:3"
        }
        lines.single { it.endsWith("INFO-MARK") }.let {
            it shouldStartWith "info:"
            it shouldContain "A.kt:3"
        }
        // element を渡さなければ、場所は付かない
        lines.single { it.endsWith("WARN-NO-ELEMENT") } shouldNotContain "A.kt"
    }

    case("API-17", "複数の Processor が同じラウンドで error を出したら、全部の error が出て、後ろの Processor も同じラウンドで実行される") {
        val events = mutableListOf<String>()

        fun provider(
            name: String,
            error: String?,
        ) = processorProvider(onFinish = { events += "$name:finish" }, onError = { events += "$name:onError" }) { ctx ->
            events += "$name:process${ctx.round}"
            if (error != null) ctx.logger.error(error)
            if (ctx.round == 1) ctx.codeGenerator.generateKotlin("g", "From$name", Dependencies.all, "package g\nobject From$name")
        }

        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(provider("p1", "ERR-ONE"))
                native(provider("p2", "ERR-TWO"))
                native(provider("p3", null))
            }
        result.isSuccess shouldBe false
        val messages = result.errors.map { it.message }
        messages.any { it.contains("ERR-ONE") } shouldBe true
        messages.any { it.contains("ERR-TWO") } shouldBe true
        // 最初の error で打ち切らず、後ろの Processor（p3）も同じラウンドで動く。全員に onError が届き、finish は誰にも呼ばれない
        events.filter { it.endsWith("process1") }.sorted() shouldBe listOf("p1:process1", "p2:process1", "p3:process1")
        events.filter { it.endsWith("onError") }.sorted() shouldBe listOf("p1:onError", "p2:onError", "p3:onError")
        events.none { it.endsWith("finish") } shouldBe true
        // 失敗したビルドの生成物は残らない（FAIL-01）
        result.generatedFiles.keys.shouldBeEmpty()
    }

    case("API-18", "同じパスへの書き込み: 後のラウンドで同じ内容なら何もせず、違う内容や同じラウンドの 2 回目はエラー（リソースも同じ）") {
        /** ラウンド 1 で [first]、ラウンド 2 で [second] をリソースとして同じパスに書く Processor。 */
        fun resourceWriter(
            first: List<String>,
            second: List<String>,
        ) = processorProvider { ctx ->
            val contents =
                if (ctx.round == 1) {
                    first
                } else if (ctx.round == 2) {
                    second
                } else {
                    emptyList()
                }
            contents.forEach { ctx.codeGenerator.generateResource("META-INF/x.txt", Dependencies.all, it.toByteArray()) }
            // ラウンド 2 に進ませるため、ラウンド 1 で別の Kotlin ファイルを 1 つ作る
            if (ctx.round == 1) ctx.codeGenerator.generateKotlin("g", "Next", Dependencies.all, "package g\nobject Next")
        }

        val same =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(resourceWriter(listOf("v1"), listOf("v1")))
            }
        same.isSuccess shouldBe true
        same.generatedFiles.getValue("resources/META-INF/x.txt") shouldBe "v1"

        val differentLater =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(resourceWriter(listOf("v1"), listOf("v2")))
            }
        differentLater.isSuccess shouldBe false
        differentLater.errors.joinToString("\n") { it.message } shouldContain "resources/META-INF/x.txt"

        val twiceInRound =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(resourceWriter(listOf("v1", "v1"), emptyList()))
            }
        twiceInRound.isSuccess shouldBe false
        twiceInRound.errors.joinToString("\n") { it.message } shouldContain "resources/META-INF/x.txt"
    }

    case("API-19", "バイナリのリソースは 1 バイトも変わらずに出力される（UTF-8 に読み替えず、改行も変えない）") {
        val project =
            EngineProject().apply {
                kotlin("A.kt", "class A")
                nativeProcessor(BinaryResourceProvider::class)
            }
        project.run().success shouldBe true
        val written = File(project.outputDir(), "resources/bin/data.bin").readBytes()
        written.toList() shouldBe BinaryResourceProvider.BYTES.toList()
    }

    case("API-20", "複数 SourceSet では、RoundContext の newFiles・changedFiles・removedFilePaths が SourceSet ごと（own のファイルだけ）の集合になる") {
        RoundFilesRecorder.records.clear()
        val project =
            EngineProject(
                sourceSets =
                    listOf(
                        EngineSourceSet("commonMain", PlatformKind.Common),
                        EngineSourceSet("jvmMain", PlatformKind.Jvm, listOf("commonMain")),
                    ),
            ).apply {
                kotlin("C.kt", "class C", "commonMain")
                kotlin("J.kt", "class J", "jvmMain")
                nativeProcessor(RoundFilesRecorderProvider::class)
            }
        val engine = AnalysisCodegenEngine()

        fun run(sourceSet: String): RoundFilesRecorder.Record {
            RoundFilesRecorder.records.clear()
            project.run(engine, sourceSet).success shouldBe true
            return RoundFilesRecorder.records.single { it.round == 1 }
        }

        // 全件ビルド: どの SourceSet も、自分の own のファイルだけが newFiles。changed・removed は空
        run("commonMain") shouldBe RoundFilesRecorder.Record("commonMain", 1, listOf("C.kt"), listOf("C.kt"), emptyList(), emptySet())
        run("jvmMain") shouldBe RoundFilesRecorder.Record("jvmMain", 1, listOf("J.kt"), listOf("J.kt"), emptyList(), emptySet())

        // jvmMain のファイルを変える: その SourceSet では changed になる。commonMain 側の集合は変わらない
        project.kotlin("J.kt", "class J { val x = 1 }", "jvmMain")
        run("jvmMain") shouldBe RoundFilesRecorder.Record("jvmMain", 1, listOf("J.kt"), listOf("J.kt"), listOf("J.kt"), emptySet())

        // jvmMain にファイルを足す: 増えたファイルは new（前回に無いので changed ではない）
        project.kotlin("J2.kt", "class J2", "jvmMain")
        run("jvmMain") shouldBe RoundFilesRecorder.Record("jvmMain", 1, listOf("J.kt", "J2.kt"), listOf("J2.kt"), emptyList(), emptySet())

        // jvmMain のファイルを消す: SourceSet ルートからの相対パスで removed に出る
        project.delete("J2.kt", "jvmMain")
        run("jvmMain") shouldBe RoundFilesRecorder.Record("jvmMain", 1, listOf("J.kt"), emptyList(), emptyList(), setOf("J2.kt"))
    }
})

// 5.3 のうち U のケース。CodeGenerator の実装は公開 API 越しにしか触れないため、エンジンを通して呼び出し時の振る舞いを見る
class NativeApiUnitTest : UnitSpec({
    case("API-06", "出力ルートの外（../、絶対パス）への書き込みが拒否される") {
        val thrown = mutableListOf<Throwable>()
        runNative {
            kotlin("a/A.kt", "package a\nclass A")
            native(
                processorProvider { ctx ->
                    if (ctx.round != 1) return@processorProvider
                    for (call in listOf<() -> Unit>(
                        { ctx.codeGenerator.generateResource("../escape.txt", Dependencies.all, byteArrayOf()) },
                        { ctx.codeGenerator.generateResource("/tmp/abs.txt", Dependencies.all, byteArrayOf()) },
                        { ctx.codeGenerator.generateKotlin("..", "Up", Dependencies.all, "") },
                    )) {
                        thrown += shouldThrow<IllegalArgumentException> { call() }
                    }
                },
            )
        }
        thrown.size shouldBe 3
    }

    case("API-13", "生成ファイルの文字コードが UTF-8、改行が LF に固定される") {
        val result =
            runNative {
                kotlin("a/A.kt", "package a\nclass A")
                native(
                    processorProvider { ctx ->
                        if (ctx.round == 1) {
                            ctx.codeGenerator.generateKotlin("a", "Crlf", Dependencies.all, "package a\r\n// 日本語のコメント\r\nobject Crlf\r\n")
                        }
                    },
                )
            }
        // generatedFiles は出力を UTF-8 として読んだもの。CR が残っていれば文字列に現れる
        result.generatedFiles.getValue("kotlin/a/Crlf.kt") shouldBe "package a\n// 日本語のコメント\nobject Crlf\n"
    }
})

private class ThrowingProvider : AnalysisCodegenProcessorProvider by processorProvider(process = { error("from process") })

private class AnalysisCodegenProviderThatThrows : AnalysisCodegenProcessorProvider {
    override fun create(environment: me.tbsten.analysis.code.gen.processor.AnalysisCodegenProcessorEnvironment) = error("from create")
}

/** API-14: 同じ JAR に置く Native 側。 */
class DualNativeProvider : AnalysisCodegenProcessorProvider by generateOnceProvider("dual", "FromNative", "package dual\nobject FromNative")

/** API-14: 同じ JAR に置く KSP 側。実行されたら FromKsp を作る（作られてはいけない）。 */
class DualKspProvider : com.google.devtools.ksp.processing.SymbolProcessorProvider {
    override fun create(environment: com.google.devtools.ksp.processing.SymbolProcessorEnvironment) =
        object : com.google.devtools.ksp.processing.SymbolProcessor {
            private var done = false

            override fun process(resolver: com.google.devtools.ksp.processing.Resolver): List<com.google.devtools.ksp.symbol.KSAnnotated> {
                if (!done) {
                    done = true
                    environment.codeGenerator
                        .createNewFile(
                            com.google.devtools.ksp.processing
                                .Dependencies(false),
                            "dual",
                            "FromKsp",
                        ).use { it.write("package dual\nobject FromKsp\n".toByteArray()) }
                }
                return emptyList()
            }
        }
}

/** API-19: バイナリ（0〜255 の全バイトと、CRLF・不正な UTF-8 の並び）をリソースとして書く Processor。 */
class BinaryResourceProvider :
    AnalysisCodegenProcessorProvider by processorProvider(process = { ctx ->
        if (ctx.round == 1) ctx.codeGenerator.generateResource("bin/data.bin", Dependencies.all, BYTES)
    }) {
    companion object {
        val BYTES: ByteArray = ByteArray(256) { it.toByte() } + byteArrayOf(0x0D, 0x0A, 0x0D, 0xC3.toByte(), 0x28, 0xFF.toByte())
    }
}

/** API-20: ラウンド 1 のファイル集合を実行単位ごとに記録する。 */
object RoundFilesRecorder {
    data class Record(
        val unit: String,
        val round: Int,
        val all: List<String>,
        val new: List<String>,
        val changed: List<String>,
        val removed: Set<String>,
    )

    val records: MutableList<Record> = java.util.concurrent.CopyOnWriteArrayList()
}

class RoundFilesRecorderProvider :
    AnalysisCodegenProcessorProvider by processorProvider(process = { ctx ->
        RoundFilesRecorder.records +=
            RoundFilesRecorder.Record(
                ctx.sourceSet.name,
                ctx.round,
                ctx.allFiles.names,
                ctx.newFiles.names,
                ctx.changedFiles.names,
                ctx.removedFilePaths,
            )
    })
