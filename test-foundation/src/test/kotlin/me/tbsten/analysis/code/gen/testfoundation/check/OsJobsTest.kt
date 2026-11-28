package me.tbsten.analysis.code.gen.testfoundation.check

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import me.tbsten.analysis.code.gen.testfoundation.CaseDeclaration
import me.tbsten.analysis.code.gen.testfoundation.CaseKind
import me.tbsten.analysis.code.gen.testfoundation.CaseOs
import me.tbsten.analysis.code.gen.testfoundation.CaseRuntime
import me.tbsten.analysis.code.gen.testfoundation.Milestone
import me.tbsten.analysis.code.gen.testfoundation.PendingCase
import java.nio.file.Files

// OS 別のケース（ADR-089）: その OS のランナーで gradlew を流す job が PR か定期実行にあるときだけ、有効なケースと数える
class OsJobsTest : FreeSpec({
    fun workflow(
        on: String,
        jobs: String,
    ): String = "name: x\n\non:\n$on\n\njobs:\n$jobs\n"

    val nightlyLike =
        workflow(
            on = "  schedule:\n    - cron: \"0 19 * * *\"\n  workflow_dispatch:",
            jobs =
                """
                |  linux:
                |    runs-on: ubuntu-latest
                |    steps:
                |      - run: ./gradlew build
                |  macos:
                |    runs-on: macos-latest
                |    steps:
                |      - run: ./gradlew build
                |  windows:
                |    runs-on: windows-latest
                |    steps:
                |      - run: ./gradlew :e2e-tests:test
                """.trimMargin(),
        )

    fun detect(text: String): Map<CaseOs, List<String>> {
        val dir = Files.createTempDirectory("acg-workflows")
        Files.writeString(dir.resolve("w.yml"), text)
        return OsJobs.detect(dir)
    }

    "定期実行の workflow にある mac と Windows の job を見つける" {
        detect(nightlyLike) shouldBe mapOf(CaseOs.Mac to listOf("w.yml:macos"), CaseOs.Windows to listOf("w.yml:windows"))
    }

    "PR ごとの workflow でもよい" {
        detect(nightlyLike.replace("schedule:", "pull_request:")).keys shouldBe setOf(CaseOs.Mac, CaseOs.Windows)
    }

    "PR でも定期実行でもない workflow（手動だけ）は数えない" {
        detect(nightlyLike.replace("  schedule:\n    - cron: \"0 19 * * *\"\n", "")).keys.shouldBeEmpty()
    }

    "gradlew を流さない job・if: false の job は数えない" {
        val text =
            workflow(
                on = "  schedule:\n    - cron: \"0 0 * * *\"",
                jobs =
                    """
                    |  macos-lint:
                    |    runs-on: macos-latest
                    |    steps:
                    |      - run: echo hello
                    |  windows:
                    |    if: false
                    |    runs-on: windows-latest
                    |    steps:
                    |      - run: ./gradlew test
                    """.trimMargin(),
            )
        detect(text).keys.shouldBeEmpty()
    }

    "matrix の os: に書いたランナーも数える" {
        val text =
            workflow(
                on = "  pull_request:",
                jobs =
                    """
                    |  build:
                    |    runs-on: ${'$'}{{ matrix.os }}
                    |    strategy:
                    |      matrix:
                    |        include:
                    |          - { fixture: kmp, os: macos-latest }
                    |    steps:
                    |      - run: ./gradlew build
                    """.trimMargin(),
            )
        detect(text).keys shouldBe setOf(CaseOs.Mac)
    }

    "job が無い OS のケースを有効にするとエラー、保留のうちは通る" {
        val inventory = listOf(CaseChecker.InventoryCase("GRD-30", "E", "M3"))

        fun check(
            pending: PendingCase?,
            jobs: Map<CaseOs, List<String>>,
        ) = CaseChecker.check(
            CaseChecker.Input(
                inventory,
                listOf(CaseDeclaration("GRD-30", "t", CaseKind.E2E, pending, "a.Spec", CaseOs.Windows)),
                osJobs = jobs,
            ),
        )
        check(null, emptyMap()).errors.single() shouldContain "Windows 専用のケースを有効にしている"
        check(null, mapOf(CaseOs.Mac to listOf("w.yml:macos"))).errors.single() shouldContain "GRD-30"
        check(null, mapOf(CaseOs.Windows to listOf("w.yml:windows"))).errors.shouldBeEmpty()
        check(PendingCase(Milestone.M3), emptyMap()).errors.shouldBeEmpty()
    }

    "OS の名前とランナーの対応" {
        CaseOs.Mac.matches("Mac OS X") shouldBe true
        CaseOs.Mac.matches("Linux") shouldBe false
        CaseOs.Windows.matches("Windows 11") shouldBe true
        CaseOs.Windows.isRunner("windows-2025") shouldBe true
        CaseOs.Mac.isRunner("ubuntu-latest") shouldBe false
    }

    "OS 別のケースは、違う OS では流れず、OS の指定が無いケースはどこでも流れる" {
        try {
            CaseRuntime.osNameOverride = "Linux"
            CaseRuntime.runsOnThisOs(CaseOs.Windows) shouldBe false
            CaseRuntime.runsOnThisOs(CaseOs.Mac) shouldBe false
            CaseRuntime.runsOnThisOs(null) shouldBe true
            CaseRuntime.osNameOverride = "Windows Server 2025"
            CaseRuntime.runsOnThisOs(CaseOs.Windows) shouldBe true
            CaseRuntime.runsOnThisOs(CaseOs.Mac) shouldBe false
        } finally {
            CaseRuntime.osNameOverride = null
        }
    }
})
