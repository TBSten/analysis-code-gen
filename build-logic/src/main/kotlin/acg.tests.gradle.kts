// ケース ID 付きテスト（ACG-37、ADR-030）を持つモジュールに適用する。
// - テストから :test-foundation（AcgSpec・PendingCase）を使えるようにする
// - collectCases: テストを実行せずに spec を生成し、ケース宣言を build/acg/cases.csv に書く（:quality:checkCaseIds が集める）
// - -Pacg.runPending=true で保留中のケースも中身を実行し、結果を build/acg/pending-runs/ に、予想外に通ったものを build/acg/unexpected-pass/ に書く（夜間の強制実行、ADR-026）
//   -Pacg.pendingTimeoutSeconds=<秒>（既定 300）で保留ケース 1 件の持ち時間、-Pacg.pendingShard=i/n で保留ケースの分割を決める（ADR-057）
// OS 別のケース（os = CaseOs.…）は、その OS で動いているときだけ流れる（ADR-089）
// 適用したモジュールは quality/build.gradle.kts の acgCases にも足すこと
plugins {
    id("acg.jvm")
}

dependencies {
    "testImplementation"(project(":test-foundation"))
}

val testSourceSet = the<SourceSetContainer>()["test"]
val casesFile = layout.buildDirectory.file("acg/cases.csv")

val collectCases =
    tasks.register<JavaExec>("collectCases") {
        group = "verification"
        description = "テストのケース宣言（ID・種別・保留）を集めて build/acg/cases.csv に書く"
        classpath = testSourceSet.runtimeClasspath
        mainClass.set("me.tbsten.analysis.code.gen.testfoundation.check.Main")
        jvmArgs("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8")
        val classDirs = testSourceSet.output.classesDirs
        val out = casesFile
        outputs.file(out)
        argumentProviders.add(
            CommandLineArgumentProvider {
                listOf("collect", "--classes", classDirs.asPath, "--out", out.get().asFile.absolutePath)
            },
        )
    }

configurations.consumable("acgCasesElements") {
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named("acg-cases")) }
    outgoing.artifact(casesFile) { builtBy(collectCases) }
}

val runPending = providers.gradleProperty("acg.runPending").orElse("false")
val pendingTimeoutSeconds = providers.gradleProperty("acg.pendingTimeoutSeconds")
val pendingShard = providers.gradleProperty("acg.pendingShard")
// OS 別のケース（CaseOs、ADR-089）: -Pacg.osCases=all で OS に関係なく流す。-Pacg.kotest.tags=os-windows のように kotest の Tag で絞れる
val osCases = providers.gradleProperty("acg.osCases")
val kotestTags = providers.gradleProperty("acg.kotest.tags")
val pendingResultsDir = layout.buildDirectory.dir("acg")

// ベンチマーク（種別 B、PERF・MEM-03 など）は 1 ケースで何十回もビルドを流し、共有ランナーでは時間が揺れる（ADR-084）。
// 既定のテスト（PR の build・夜間）には含めず、-Pacg.bench=true のときだけ流す。そのときは B だけを流す（定期ベンチ bench.yml が使う）
val runBench = providers.gradleProperty("acg.bench").orElse("false")

// 時間のかかるケース（case(slow = true)、RW-ALL-I1 など。ADR-092）も PR の build・夜間には含めず、-Pacg.slow=true のときだけ（slow だけを）流す。ci.yml の rw-incremental job が使う
val runSlow = providers.gradleProperty("acg.slow").orElse("false")

tasks.withType<Test>().configureEach {
    inputs.property("acg.bench", runBench)
    inputs.property("acg.slow", runSlow)
    systemProperty(
        "kotest.tags",
        when {
            runBench.get().toBoolean() -> "kind-B"
            runSlow.get().toBoolean() -> "slow"
            else -> "!kind-B & !slow"
        },
    )
    inputs.property("acg.runPending", runPending)
    systemProperty("acg.runPending", runPending.get())
    pendingTimeoutSeconds.orNull?.let { systemProperty("acg.pendingTimeoutSeconds", it) }
    osCases.orNull?.let {
        inputs.property("acg.osCases", it)
        systemProperty("acg.osCases", it)
    }
    kotestTags.orNull?.let {
        inputs.property("acg.kotest.tags", it)
        systemProperty("kotest.tags", it)
    }
    pendingShard.orNull?.let {
        inputs.property("acg.pendingShard", it)
        systemProperty("acg.pendingShard", it)
    }
    if (runPending.get().toBoolean()) {
        // 夜間の強制実行は毎回中身を流す（保留ケースの結果はテスト結果のキャッシュに載せない）。
        // どのケースで時間がかかったかをログで追えるよう、始まり・終わりも出す（ADR-057）
        outputs.upToDateWhen { false }
        testLogging.events("started", "passed", "failed")
    }
    val resultsDir = pendingResultsDir.get().asFile
    systemProperty("acg.pendingResultsDir", resultsDir.absolutePath)
    // 前回の強制実行の結果が残らないよう、実行前に消す
    doFirst {
        resultsDir.resolve("pending-runs").deleteRecursively()
        resultsDir.resolve("unexpected-pass").deleteRecursively()
    }
}
