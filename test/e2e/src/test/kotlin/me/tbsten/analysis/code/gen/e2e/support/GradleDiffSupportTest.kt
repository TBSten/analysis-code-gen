package me.tbsten.analysis.code.gen.e2e.support

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import me.tbsten.analysis.code.gen.differential.DiagnosticRecord
import me.tbsten.analysis.code.gen.differential.DiffInput
import me.tbsten.analysis.code.gen.differential.DiffSource
import me.tbsten.analysis.code.gen.differential.EngineKind
import me.tbsten.analysis.code.gen.pbt.processor.ProcessorId

// Gradle で K と B を比べる口（GradleDiffSupport.kt、ADR-162）の補助テスト（ケース ID なし）。ビルドは流さず、組み立てだけを確かめる

private fun input(vararg sources: Pair<String, String>) =
    DiffInput(
        name = "t",
        sources = sources.map { (path, content) -> DiffSource(path, content) },
        processors = listOf(realProcessor(ProcessorId.CRM)),
    )

class GradleDiffSupportTest : FreeSpec({
    "カタログの FILE の値をモジュール・SourceSet・パスに分ける" {
        SplitFile.of("shared/commonMain/com/a/B.kt") shouldBe SplitFile("shared", "commonMain", "com/a/B.kt")
        SplitFile.of("commonMain/com/a/B.kt") shouldBe SplitFile("", "commonMain", "com/a/B.kt")
        SplitFile.of("main/com/a/B.kt") shouldBe SplitFile("", "main", "com/a/B.kt")
        SplitFile.of("B.kt") shouldBe SplitFile("", "main", "B.kt")
    }

    "SourceSet を jvm・js・android・common に割り当てる（Native 系は js に寄せ、テストは扱わない）" {
        mapOf(
            "commonMain" to GradleSourceSet.COMMON,
            "main" to GradleSourceSet.COMMON,
            "jvmMain" to GradleSourceSet.JVM,
            "jvmAndAndroidMain" to GradleSourceSet.JVM,
            "androidMain" to GradleSourceSet.ANDROID,
            "jsMain" to GradleSourceSet.JS,
            "iosMain" to GradleSourceSet.JS,
            "iosArm64Main" to GradleSourceSet.JS,
            "appleMain" to GradleSourceSet.JS,
            "nativeMain" to GradleSourceSet.JS,
            "wasmJsMain" to GradleSourceSet.JS,
        ).forEach { (name, expected) -> GradleSourceSet.of(name) shouldBe expected }
        listOf("test", "commonTest", "jvmTest", "androidUnitTest").forEach { GradleSourceSet.of(it) shouldBe null }
    }

    "SourceSet が 2 つ以上に割り当たる入力だけ Gradle で流す" {
        val multi = input("shared/commonMain/a/A.kt" to "package a", "shared/jvmMain/a/B.kt" to "package a")
        multi.needsGradle() shouldBe true
        // commonMain だけ・main だけ・両方の混在（どちらも common に割り当たる）は同じプロセス内で足りる
        input("shared/commonMain/a/A.kt" to "package a").needsGradle() shouldBe false
        input("main/a/A.kt" to "package a", "shared/commonMain/a/B.kt" to "package a").needsGradle() shouldBe false
        // テストの SourceSet は扱わない（同じプロセス内のまま）
        input("shared/commonMain/a/A.kt" to "package a", "shared/jvmTest/a/B.kt" to "package a").needsGradle() shouldBe false
    }

    "ファイルを割り当てた SourceSet のディレクトリに書き、K は ksp、B は Compilation ごとの processor を書く" {
        val multi =
            input(
                "shared/commonMain/com/example/P.kt" to "package com.example",
                "shared/iosMain/com/example/I.kt" to "package com.example",
                "shared/jvmMain/com/example/J.kt" to "package com.example",
            )
        val layout = GradleLayout.of(multi, listOf(ProcessorId.CRM)).shouldNotBeNullValue()
        layout.files.keys.toList() shouldContainExactly
            listOf(
                "src/commonMain/kotlin/com/example/P.kt",
                "src/jsMain/kotlin/com/example/I.kt",
                "src/jvmMain/kotlin/com/example/J.kt",
            )
        val k = layout.buildScript(EngineKind.K, listOf(ProcessorId.CRM), mapOf("cream.escapeDot" to "replace-to-underscore"))
        k shouldContain "alias(libs.plugins.ksp)"
        k shouldContain "add(\"kspJvm\", rw.cream.ksp)"
        k shouldContain "add(\"kspJs\", rw.cream.ksp)"
        k shouldContain "arg(\"cream.escapeDot\", \"replace-to-underscore\")"
        k shouldNotContain "androidLibrary"
        val b = layout.buildScript(EngineKind.B, listOf(ProcessorId.CRM), emptyMap())
        b shouldContain "id(\"me.tbsten.analysis.code.gen\")"
        b shouldContain "named(\"jvmMain\") { processor(rw.cream.ksp) }"
        b shouldContain "named(\"jsMain\") { processor(rw.cream.ksp) }"
        layout.tasks(EngineKind.K) shouldContainExactly listOf("compileKotlinJvm", "kspKotlinJs")
        layout.tasks(EngineKind.B) shouldContainExactly listOf("compileKotlinJvm", "analysisCodeGenJsMainCompilation")
    }

    // 毎時 PBT の XD-06 を Gradle で流したときに見つけた（ADR-172）。空白区切りだと `processor(a) processor(b)` が中置の呼び出しになり、B は生成物 0 件で「成功」した
    "B のビルドスクリプトは、組の Processor を文として区切って登録する" {
        val input =
            input(
                "shared/commonMain/com/example/P.kt" to "package com.example",
                "shared/jvmMain/com/example/J.kt" to "package com.example",
            )
        val ids = listOf(ProcessorId.CRM, ProcessorId.KOI)
        val layout = GradleLayout.of(input, ids).shouldNotBeNullValue()
        layout.buildScript(EngineKind.B, ids, emptyMap()) shouldContain
            "named(\"jvmMain\") { processor(rw.cream.ksp); processor(rw.koin.compiler) }"
    }

    // ADR-172: KSP2 の Processor の順は Gradle の classpath の順で、書いた順にならない（koin と room は room が先）。B は K と同じ順で動かして比べる
    "K のログから Processor の実行順を読み、B は同じ順で流す" {
        val log =
            "i: [ksp] loaded provider(s): [androidx.room.RoomKspProcessor\$Provider, org.koin.compiler.BuilderProcessorProvider]\n" +
                "i: [ksp] Processor 'x' has not opted in"
        GradleProcessorOrder.parseKspProviderOrder(log) shouldContainExactly listOf(ProcessorId.ROM, ProcessorId.KOI)
        GradleProcessorOrder.parseKspProviderOrder("何も無い") shouldContainExactly emptyList()

        val written = listOf(ProcessorId.KOI, ProcessorId.ROM)
        GradleProcessorOrder.orderFor(written) shouldContainExactly written
        GradleProcessorOrder.record(written, GradleProcessorOrder.parseKspProviderOrder(log))
        GradleProcessorOrder.orderFor(written) shouldContainExactly listOf(ProcessorId.ROM, ProcessorId.KOI)
        // 書いた順が逆の組でも、同じ ID の組なら K の順になる
        GradleProcessorOrder.orderFor(listOf(ProcessorId.ROM, ProcessorId.KOI)) shouldContainExactly
            listOf(ProcessorId.ROM, ProcessorId.KOI)
        // 組が合わない記録は覚えない
        GradleProcessorOrder.record(listOf(ProcessorId.CRM, ProcessorId.KIN), listOf(ProcessorId.CRM))
        GradleProcessorOrder.orderFor(listOf(ProcessorId.CRM, ProcessorId.KIN)) shouldContainExactly
            listOf(ProcessorId.CRM, ProcessorId.KIN)
    }

    "Gradle の出力からコンパイラのエラーと警告を位置つきで集める" {
        val out =
            """
            e: file:///tmp/acg-e2e1/project/src/jvmMain/kotlin/com/example/J.kt:12:5 Unresolved reference 'x'.
            w: file:///tmp/acg-e2e1/project/build/generated/ksp/jvm/jvmMain/kotlin/com/example/G.kt:3:1 Something
            > Task :compileKotlinJvm FAILED
            """.trimIndent()
        val diagnostics = compilerDiagnostics(out)
        diagnostics.map { it.severity } shouldContainExactly listOf(DiagnosticRecord.Severity.Error, DiagnosticRecord.Severity.Warning)
        diagnostics.map { it.location } shouldContainExactly listOf("jvmMain/kotlin/com/example/J.kt:12", "generated/com/example/G.kt:3")
    }
})

private fun <T : Any> T?.shouldNotBeNullValue(): T = this ?: error("null だった")
