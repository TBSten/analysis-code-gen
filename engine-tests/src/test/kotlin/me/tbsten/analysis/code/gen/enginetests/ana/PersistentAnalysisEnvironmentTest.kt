@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.ana

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import me.tbsten.analysis.code.gen.analysis.AnalysisEnvironment
import me.tbsten.analysis.code.gen.analysis.ModuleId
import me.tbsten.analysis.code.gen.analysis.SourceChangeSet
import me.tbsten.analysis.code.gen.analysis.SourceFileId
import me.tbsten.analysis.code.gen.analysis.StandaloneAnalysisEnvironmentFactory
import me.tbsten.analysis.code.gen.enginetests.support.EngineProject
import me.tbsten.analysis.code.gen.enginetests.support.EngineSourceSet
import me.tbsten.analysis.code.gen.model.ProjectModel
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClass

// ID の無い補助テスト（ADR-140）。ビルドをまたいで AA のセッションを保つときの、使い回してよい条件と、巻き戻しの正しさ

private val MAIN = ModuleId("main")

private fun cid(fqn: String) = ClassId(FqName(fqn.substringBeforeLast('.')), Name.identifier(fqn.substringAfterLast('.')))

private fun AnalysisEnvironment.superclassOf(className: String): String? =
    analyze(sourceModule(MAIN)) {
        val cls = findClass(cid(className)) as KaClassSymbol
        cls.superTypes
            .filterIsInstance<KaClassType>()
            .map { it.classId.asFqNameString() }
            .firstOrNull { it != "kotlin.Any" }
    }

private fun AnalysisEnvironment.classExists(className: String): Boolean = analyze(sourceModule(MAIN)) { findClass(cid(className)) != null }

/** [pkg] の [name] という空のクラスだけを持つ jar を [jar] に書く（JDK のコンパイラで作る）。 */
private fun writeJarWithClass(
    jar: java.io.File,
    pkg: String,
    name: String,
) {
    val work =
        java.nio.file.Files
            .createTempDirectory("acg-jar")
            .toFile()
    val source = work.resolve("$pkg/$name.java").apply { parentFile.mkdirs() }
    source.writeText("package $pkg; public class $name {}")
    val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
    check(compiler.run(null, null, null, "-d", work.path, source.path) == 0) { "javac が失敗した" }
    java.util.jar.JarOutputStream(jar.outputStream()).use { out ->
        out.putNextEntry(java.util.jar.JarEntry("$pkg/$name.class"))
        out.write(work.resolve("$pkg/$name.class").readBytes())
        out.closeEntry()
    }
    work.deleteRecursively()
}

private val GENERATED = SourceFileId("build/analysisCodeGen/staging/main/kotlin/a/Base.kt")

private fun AnalysisEnvironment.addBase(content: String) {
    applyChanges(SourceChangeSet(MAIN, mapOf(GENERATED to content), emptyMap(), emptySet()))
}

/** stdlib の `kotlin.collections` のトップレベル関数 `listOf` の数と、[className] の上位型（ライブラリの宣言の写しを使う）。 */
private fun AnalysisEnvironment.libraryFacts(className: String): Pair<Int, String?> =
    analyze(sourceModule(MAIN)) {
        findTopLevelCallables(FqName("kotlin.collections"), Name.identifier("listOf")).count() to
            (findClass(cid(className)) as KaClassSymbol)
                .superTypes
                .filterIsInstance<KaClassType>()
                .map { it.classId.asFqNameString() }
                .firstOrNull { it != "kotlin.Any" }
    }

class PersistentAnalysisEnvironmentTest : IntegrationSpec({
    afterTest { StandaloneAnalysisEnvironmentFactory.clearPersistentSessions() }

    "持ち越すとき手放すライブラリの宣言の写しは、次に要れば作り直されて、同じ結果になる（ADR-153）" {
        val project = EngineProject()
        project.kotlin(
            "a/User.kt",
            "package a\nclass User : Base(), Comparable<User> {\n    val names: List<String> = listOf(\"x\")\n    override fun compareTo(other: User) = names.size - other.names.size\n}",
        )
        project.kotlin("a/Base.kt", "package a\nopen class Base")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        val first = factory.create(project.model(), "main").use { it.libraryFacts("a.User") }
        first.first shouldBeGreaterThan 0
        first.second shouldBe "a.Base"
        // 閉じるたびに、持ち越す前に手放される。2 回目・3 回目も同じ（同じセッションを使い回す）
        repeat(2) {
            factory.create(project.model(), "main").use { env ->
                env.sessionOrigin shouldBe "reused"
                env.libraryFacts("a.User") shouldBe first
            }
        }
    }

    "保った環境から外れた古い KtFile を解析すると、黙って解析されずファイル名つきの例外になる。外れていないファイルは使える（LIF-03、ADR-159）" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User")
        project.kotlin("a/Keep.kt", "package a\nclass Keep")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        val first = factory.create(project.model(), "main")
        val oldUser = first.kotlinFiles(MAIN).first { it.name == "User.kt" }
        val keep = first.kotlinFiles(MAIN).first { it.name == "Keep.kt" }
        first.addBase("package a\nopen class Base")
        val generated = first.kotlinFiles(MAIN).first { it.name == "Base.kt" }
        first.close()

        project.kotlin("a/User.kt", "package a\nclass User { val changed = 1 }")
        factory.create(project.model(), "main").use { env ->
            env.sessionOrigin shouldBe "updated (1 files)"
            // ⭐️ 環境から外した書き換え前の KtFile と、巻き戻した生成物は、project が生きていても使えない
            val replaced = shouldThrow<IllegalStateException> { analyze(oldUser) { } }
            replaced.message shouldContain "User.kt"
            replaced.javaClass.simpleName shouldContain "Invalid"
            shouldThrow<IllegalStateException> { analyze(generated) { } }.message shouldContain "Base.kt"
            // 変わっていないファイルは同じ PSI のまま使える
            env.kotlinFiles(MAIN).first { it.name == "Keep.kt" } shouldBeSameInstanceAs keep
            analyze(keep) { ((keep.declarations.single() as KtClass).symbol as KaClassSymbol).classId!!.asFqNameString() } shouldBe "a.Keep"
            env.kotlinFiles(MAIN).first { it.name == "User.kt" }.let { analyze(it) { (it.declarations.single() as KtClass).name } } shouldBe
                "User"
        }
    }

    "入力が同じなら次の環境で同じセッションを使い、前のビルドの生成物は見えない" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User : Base()")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        val first = factory.create(project.model(), "main")
        val firstProject = first.project
        val user = first.kotlinFiles(MAIN).single()
        first.addBase("package a\nopen class Base")
        first.superclassOf("a.User") shouldBe "a.Base"
        first.close()

        val second = factory.create(project.model(), "main")
        second.use {
            it.project shouldBeSameInstanceAs firstProject
            // ⭐️ 生成物は外れて、最初のソースだけに戻っている。PSI は同じものを使う
            it.kotlinFiles(MAIN).single() shouldBeSameInstanceAs user
            it.superclassOf("a.User") shouldBe null
            // 同じパスに別の中身を書いても、新しい中身で解析する
            it.addBase("package a\nopen class Root\nopen class Base : Root()")
            it.superclassOf("a.User") shouldBe "a.Base"
            it.superclassOf("a.Base") shouldBe "a.Root"
        }
    }

    "Kotlin のソースが変わった・消えた・増えたときは、環境を作り直さず中で更新して、新しい中身で解析する（ADR-143）" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User : Base()")
        project.kotlin("a/Other.kt", "package a\nopen class Other")
        project.kotlin("a/Base0.kt", "package a\nopen class Base")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()

        fun run(block: (AnalysisEnvironment) -> Unit): Pair<Any, String> {
            factory.create(project.model(), "main").use { env ->
                block(env)
                return env.project to env.sessionOrigin
            }
        }
        val (firstProject, firstOrigin) = run { it.superclassOf("a.User") shouldBe "a.Base" }
        firstOrigin shouldBe "created (保っている環境が無い)"
        // 同じ入力: そのまま使い回す
        run { }.second shouldBe "reused"

        // 変更: 同じセッションの中で更新する。上位型が変わる
        project.kotlin("a/User.kt", "package a\nclass User : Other()")
        val (afterModify, modifyOrigin) = run { it.superclassOf("a.User") shouldBe "a.Other" }
        afterModify shouldBeSameInstanceAs firstProject
        modifyOrigin shouldBe "updated (1 files)"

        // 削除: 消えたクラスは見えず、そのファイルは一覧からも外れる
        project.delete("a/Base0.kt")
        val (afterDelete, _) =
            run {
                it.kotlinFiles(MAIN).map { f -> f.name } shouldBe listOf("Other.kt", "User.kt")
                it.classExists("a.Base") shouldBe false
                it.classExists("a.Other") shouldBe true
            }
        afterDelete shouldBeSameInstanceAs firstProject

        // 追加
        project.kotlin("a/New.kt", "package a\nclass New : Other()")
        run {
            it.kotlinFiles(MAIN).map { f -> f.name } shouldBe listOf("New.kt", "Other.kt", "User.kt")
            it.superclassOf("a.New") shouldBe "a.Other"
        }

        // 消したファイルを別の中身で戻す（Bench の delete → revert と同じ）
        project.kotlin("a/Base0.kt", "package a\nopen class Base : Other()")
        val (afterRestore, _) =
            run {
                it.superclassOf("a.Base") shouldBe "a.Other"
                it.classExists("a.Base") shouldBe true
            }
        afterRestore shouldBeSameInstanceAs firstProject
    }

    "環境の中で更新した結果は、新しく作った環境と同じになる" {
        val project = EngineProject()
        project.kotlin("p/A.kt", "package p\nopen class A")
        project.kotlin("p/B.kt", "package p\nclass B : A()")
        project.kotlin("q/C.kt", "package q\nclass C")
        val persistent = StandaloneAnalysisEnvironmentFactory.persistent()
        val fresh = StandaloneAnalysisEnvironmentFactory()
        persistent.create(project.model(), "main").close()

        fun snapshotOf(env: AnalysisEnvironment): Map<String, String?> =
            listOf("p.A", "p.B", "p.D", "q.C", "q.E").associateWith { name ->
                if (!env.classExists(name)) "(none)" else env.superclassOf(name)
            }

        // 変更・削除・追加・パッケージごと消える・パッケージが増える、を順に重ねる
        val steps: List<() -> Unit> =
            listOf(
                { project.kotlin("p/B.kt", "package p\nclass B") },
                { project.kotlin("p/D.kt", "package p\nclass D : A()") },
                { project.delete("q/C.kt") },
                { project.kotlin("q/E.kt", "package q\nclass E") },
                { project.kotlin("p/A.kt", "package p\nopen class A\nclass Extra") },
            )
        steps.forEach { step ->
            step()
            val expected = fresh.create(project.model(), "main").use(::snapshotOf)
            val actual =
                persistent.create(project.model(), "main").use {
                    it.sessionOrigin shouldBe "updated (1 files)"
                    snapshotOf(it)
                }
            actual shouldBe expected
        }
    }

    "クラスパスの出力ディレクトリや jar が変わったときは、それを持つ環境だけを作り直し、古い jar の目次を使わない（ADR-143）" {
        val a = EngineProject()
        val b = EngineProject()
        a.kotlin("a/A.kt", "package a\nclass A")
        b.kotlin("b/B.kt", "package b\nclass B")
        // a のプロジェクト依存の出力（クラスのディレクトリ）と、同じ場所に作り直される jar
        val classesDir = a.root.resolve("build/dep/classes").apply { mkdirs() }
        classesDir.resolve("Dep.class").writeBytes(byteArrayOf(1))
        val jar = a.root.resolve("build/dep/dep.jar")
        jar.parentFile.mkdirs()
        writeJarWithClass(jar, "xa", "Xa")

        fun modelOfA() =
            a.model().let { m ->
                m.copy(compilations = m.compilations.map { c -> c.copy(classpath = c.classpath + classesDir.path + jar.path) })
            }

        fun AnalysisEnvironment.hasClass(fqn: String) = classExists(fqn)

        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        factory.create(modelOfA(), "main").use {
            it.hasClass("xa.Xa") shouldBe true
            it.hasClass("xb.Xb") shouldBe false
        }
        factory.create(b.model(), "main").close()

        classesDir.resolve("Dep.class").writeBytes(byteArrayOf(2))
        factory.create(modelOfA(), "main").use { it.sessionOrigin shouldBe "created (クラスパスが変わった)" }
        // 関係のない b の環境は残っている
        factory.create(b.model(), "main").use { it.sessionOrigin shouldBe "reused" }

        // jar を別の中身で作り直す。a の環境だけが作り直しになり、古い jar の目次は見えない。b の環境は残る
        writeJarWithClass(jar, "xb", "Xb")
        factory.create(modelOfA(), "main").use {
            it.sessionOrigin shouldBe "created (クラスパスが変わった)"
            it.hasClass("xb.Xb") shouldBe true
            it.hasClass("xa.Xa") shouldBe false
        }
        factory.create(b.model(), "main").use { it.sessionOrigin shouldBe "reused" }
    }

    "Java が変わったとき・更新が多いときは作り直す（ADR-143）" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User")
        project.java("a/J.java", "package a; public class J {}")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        factory.create(project.model(), "main").close()
        project.java("a/J.java", "package a; public class J { int x; }")
        factory.create(project.model(), "main").use { it.sessionOrigin shouldBe "created (ソースが変わった)" }
        // 何度も更新したあとは作り直して、1 つにまとめる
        var recreated = false
        repeat(12) { i ->
            project.kotlin("a/User.kt", "package a\nclass User { val v$i = $i }")
            factory.create(project.model(), "main").use { env ->
                if (env.sessionOrigin.startsWith("created")) recreated = true
                env.classExists("a.User") shouldBe true
            }
        }
        recreated shouldBe true
    }

    "Java の生成物を足した環境も次のビルドに持ち越せる。前のビルドの Java は見えず、同じパスの新しい Java は読み直す（ADR-151）" {
        val project = EngineProject()
        project.kotlin("a/Base2.kt", "package a\nopen class Base2")
        project.kotlin("a/Base3.kt", "package a\nopen class Base3")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        val generated = SourceFileId("build/analysisCodeGen/staging/main/java/a/GenJava.java")

        fun AnalysisEnvironment.addJava(content: String) {
            applyChanges(SourceChangeSet(MAIN, mapOf(generated to content), emptyMap(), emptySet()))
        }

        val first = factory.create(project.model(), "main")
        first.classExists("a.GenJava") shouldBe false
        first.addJava("package a; public class GenJava extends Base2 {}")
        first.superclassOf("a.GenJava") shouldBe "a.Base2"
        first.javaFiles(MAIN).map { it.name } shouldBe listOf("GenJava.java")
        val firstProject = first.project
        first.close()

        // 次のビルド: 同じセッション。前のビルドの Java は見えない。同じパスに別の中身を足すと、新しい中身で読む
        val second = factory.create(project.model(), "main")
        second.sessionOrigin shouldBe "reused"
        second.project shouldBeSameInstanceAs firstProject
        second.classExists("a.GenJava") shouldBe false
        second.javaFiles(MAIN) shouldBe emptyList()
        second.addJava("package a; public class GenJava extends Base3 {}")
        second.superclassOf("a.GenJava") shouldBe "a.Base3"
        second.close()

        // さらに次のビルドで、Java を作らなかった（入力が変わって出なくなった）ときも、前の Java は残らない
        val third = factory.create(project.model(), "main")
        third.sessionOrigin shouldBe "reused"
        third.classExists("a.GenJava") shouldBe false
        third.close()
    }

    "clean で一時的に消える・空になる出力ディレクトリは、ほかの実行単位のセッションを捨てる理由にしない（ADR-151）" {
        // main の出力ディレクトリ（build/classes/kotlin/main）をクラスパスに持つ「test」と、持たない「main」。
        // `clean` は main の出力を消し、test の実行単位が借りる前に compileKotlin が同じ中身で作り直す
        val project = EngineProject(listOf(EngineSourceSet("main"), EngineSourceSet("test")))
        project.kotlin("a/User.kt", "package a\nclass User")
        val classes = project.root.resolve("build/classes/kotlin/main")

        fun model(): ProjectModel {
            val base = project.model()
            val withClasses = base.compilations.map { if (it.name == "test") it.copy(classpath = it.classpath + classes.path) else it }
            return base.copy(compilations = withClasses)
        }

        fun origin(unit: String): String = StandaloneAnalysisEnvironmentFactory.persistent().create(model(), unit).use { it.sessionOrigin }

        fun compile() {
            classes.resolve("a").mkdirs()
            classes.resolve("a/User.class").writeText("same bytes")
        }
        compile()
        origin("main") shouldBe "created (保っている環境が無い)"
        origin("test") shouldBe "created (保っている環境が無い)"

        // clean: 出力が消える。main を借りても test の保持セッションは巻き込まれず、main は使い回せる
        classes.deleteRecursively()
        origin("main") shouldBe "reused"
        // 空のディレクトリが作られても同じ（Gradle は clean のあとに空のディレクトリを作ることがある）
        classes.mkdirs()
        origin("main") shouldBe "reused"
        // compileKotlin が同じ中身で作り直す。test は借りるときに元の中身に戻っているので使い回せる
        compile()
        origin("test") shouldBe "reused"

        // 中身が本当に変わったら、その実行単位は作り直す（main には関係ない）
        classes.resolve("a/User.class").writeText("different bytes")
        origin("main") shouldBe "reused"
        origin("test") shouldBe "created (クラスパスが変わった)"
    }

    "変更・削除を含む applyChanges をした環境と、失敗した環境は、次のビルドに持ち越さない" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User : Base()")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        val first = factory.create(project.model(), "main")
        first.addBase("package a\nopen class Base")
        first.applyChanges(SourceChangeSet(MAIN, emptyMap(), mapOf(GENERATED to "package a\nopen class Base"), emptySet()))
        val firstProject = first.project
        first.close()
        val second = factory.create(project.model(), "main")
        (second.project === firstProject) shouldBe false
        val secondProject = second.project
        second.invalidate()
        second.close()
        val third = factory.create(project.model(), "main")
        (third.project === secondProject) shouldBe false
        third.use { it.superclassOf("a.User") shouldBe null }
    }
})
