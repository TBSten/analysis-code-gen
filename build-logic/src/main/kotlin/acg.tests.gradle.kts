// ケース ID 付きテスト（ACG-37、ADR-030）を持つモジュールに適用する。
// - テストから :test-foundation（AcgSpec・PendingCase）を使えるようにする
// - collectCases: テストを実行せずに spec を生成し、ケース宣言を build/acg/cases.csv に書く（:quality:checkCaseIds が集める）
// - -Pacg.runPending=true で保留中のケースも中身を実行し、結果を build/acg/pending-runs/ に、予想外に通ったものを build/acg/unexpected-pass/ に書く（夜間の強制実行、ADR-026）
//   -Pacg.pendingTimeoutSeconds=<秒>（既定 300）で保留ケース 1 件の持ち時間、-Pacg.pendingShard=i/n で保留ケースの分割を決める（ADR-057）
// OS 別のケース（os = CaseOs.…）は、その OS で動いているときだけ流れる（ADR-089）
// 適用したモジュールは test/quality/build.gradle.kts の acgCases にも足すこと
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

// 毎時の job だけが流すケース（case(hourly = true)、XD-11。ADR-126）も PR の build・夜間には含めず、-Pacg.hourly=true のときだけ（hourly だけを）流す。
// 毎時の job が持ち回る網羅の記録（.pbt-state/coverage）を読むので、PR の CI では前提が無く通らない。pbt-hourly.yml の job xd が使う
val runHourly = providers.gradleProperty("acg.hourly").orElse("false")

tasks.withType<Test>().configureEach {
    inputs.property("acg.bench", runBench)
    inputs.property("acg.slow", runSlow)
    inputs.property("acg.hourly", runHourly)
    // ⭐️ CI では始まり・終わりをログに出す（止まったテストを run_with_watchdog.py が特定する。ADR-118）
    if (System.getenv("CI") == "true") testLogging.events("started", "passed", "failed")
    systemProperty(
        "kotest.tags",
        when {
            runBench.get().toBoolean() -> "kind-B"
            runSlow.get().toBoolean() -> "slow"
            runHourly.get().toBoolean() -> "hourly"
            else -> "!kind-B & !slow & !hourly"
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
    if (runHourly.get().toBoolean()) {
        // 毎時のケース（XD-11 と、その補助）は .pbt-state/coverage（入力に数えない状態）を読み書きするので、入力が同じでも毎回流す
        outputs.upToDateWhen { false }
    }
    if (runPending.get().toBoolean()) {
        // 夜間の強制実行は毎回中身を流す（保留ケースの結果はテスト結果のキャッシュに載せない）。
        // どのケースで時間がかかったかをログで追えるよう、始まり・終わりも出す（ADR-057）
        outputs.upToDateWhen { false }
        testLogging.events("started", "passed", "failed")
    }
    // ⭐️ 定期実行・診断の流し（Bench・保留の強制・毎時・OS 別・Tag で絞った dispatch）は、ビルドキャッシュから前回の結果を戻さない。
    // 同じ sha・同じ入力で流し直すと test が FROM-CACHE になり、流していないのに前回の JUnit XML が「今回の pass」として進捗の窓に積まれる（ADR-149）
    if (runBench.get().toBoolean() || runHourly.get().toBoolean() || runPending.get().toBoolean() || kotestTags.isPresent || osCases.isPresent) {
        outputs.doNotCacheIf("定期実行・診断の流しは毎回中身を流す（ADR-149）") { true }
    }
    val resultsDir = pendingResultsDir.get().asFile
    systemProperty("acg.pendingResultsDir", resultsDir.absolutePath)
    // 前回の強制実行の結果が残らないよう、実行前に消す
    doFirst {
        resultsDir.resolve("pending-runs").deleteRecursively()
        resultsDir.resolve("unexpected-pass").deleteRecursively()
    }
}

// テストクラスの分割実行（ACG-86、ADR-106）: -Pacg.testShard=i/n で、テストクラスを n 個に分け、i 番目だけを流す。
// CI の e2e-tests が 1 つの JVM で 30 分を超えて timeout に近づいたので、job を n 個に分けて並列に流す。
// 分け方: クラスの重み（ソースの有効な case( の数 + 4。保留は数えない。1 ファイルに複数のクラスがあれば等分。テストでない補助のクラスは 0）が大きい順に、いまの合計が最も小さい分割へ入れていく。
// + 4 はクラスごとの固定費（フィクスチャのビルドなど）。ケースが 1 つのクラスも 0.5〜1.5 分かかるため、ケース数だけだと偏った（ACG-86 の最初の実測: 分割ごとの test が 15 / 5 / 5 分）
// 入力（テストのソースとクラス）だけで決まるので、どの job でも同じ分け方になり、n 個を全部流せば分割しないときと同じになる。
// 入力が変わらないときだけキャッシュに載るよう、分割の指定をタスクの入力にする
val testShard = providers.gradleProperty("acg.testShard")

tasks.withType<Test>().configureEach {
    val spec = testShard.orNull ?: return@configureEach
    inputs.property("acg.testShard", spec)
    val parts = spec.split("/")
    require(parts.size == 2 && parts[0].toIntOrNull() != null && parts[1].toIntOrNull() != null) {
        "acg.testShard は i/n（0 <= i < n）で書く: '$spec'"
    }
    val index = parts[0].toInt()
    val count = parts[1].toInt()
    require(count > 0 && index in 0 until count) { "acg.testShard は i/n（0 <= i < n）で書く: '$spec'" }
    val sourceDirs = project.extensions.getByType<SourceSetContainer>()["test"].allSource.srcDirs
    // 分割の中にクラスが 1 つも無くても落とさない（クラスが少ないモジュールに n を大きく指定したとき）
    filter.isFailOnNoMatchingTests = false
    doFirst {
        val classes = mutableListOf<String>()
        testClassesDirs.asFileTree.visit {
            val path = relativePath.pathString
            if (!isDirectory && path.endsWith(".class") && !path.contains('$')) {
                classes += path.removeSuffix(".class").replace('/', '.')
            }
        }
        // 重み: ソースの有効な case( の数 + 4。1 つのファイルに複数のテストクラスがあれば、case( の数は等分する。
        // + 4 はクラスごとの固定費（フィクスチャのビルドなど。ケースが 1 つのクラスも 0.5〜1.5 分かかる）。*Test・*Tests でない補助のクラスは 0
        val caseLine = Regex("""^\s*case\(""")
        // 1 ケースが数分かかるクラスは、ファイルの先頭近くに `// shard-weight: <数>` を書いて重みを直接指定する（ADR-110）
        val explicitWeight = Regex("""^//\s*shard-weight:\s*(\d+)""")
        val classDecl = Regex("""^(?:internal |public )?(?:class|object) (\w+)""")
        val weights = mutableMapOf<String, Int>()
        sourceDirs.filter { it.isDirectory }.forEach { dir ->
            dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
                val lines = file.readLines()
                val pkg = file.parentFile.relativeTo(dir).path.replace(File.separatorChar, '.')
                val prefix = if (pkg.isEmpty()) "" else "$pkg."
                val n = lines.firstNotNullOfOrNull { explicitWeight.find(it)?.groupValues?.get(1)?.toInt() }
                    ?: lines.count { caseLine.containsMatchIn(it) && !it.contains("pending") }
                val specs = lines.mapNotNull { classDecl.find(it)?.groupValues?.get(1) }.filter { it.endsWith("Test") || it.endsWith("Tests") }
                specs.forEach { weights["$prefix$it"] = n / specs.size + 4 }
            }
        }
        val load = IntArray(count)
        val mine = mutableListOf<String>()
        classes.sortedWith(compareBy({ -(weights[it] ?: 0) }, { it })).forEach { name ->
            val target = load.indices.minByOrNull { load[it] }!!
            load[target] += weights[name] ?: 0
            if (target == index) mine += name
        }
        logger.lifecycle("acg.testShard=$spec: 全 ${classes.size} クラスのうち ${mine.size} クラスを流す（重み ${load.joinToString("/")}）")
        // includeTestsMatching が 1 つも無いと全部流れてしまうので、どれにも当たらない名前を入れる
        if (mine.isEmpty()) filter.includeTestsMatching("acg.testShard.NoSuchClass")
        mine.forEach { filter.includeTestsMatching(it) }
    }
}
