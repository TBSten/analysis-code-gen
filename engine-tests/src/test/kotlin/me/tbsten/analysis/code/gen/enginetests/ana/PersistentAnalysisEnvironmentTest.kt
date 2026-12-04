@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.ana

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import me.tbsten.analysis.code.gen.analysis.AnalysisEnvironment
import me.tbsten.analysis.code.gen.analysis.ModuleId
import me.tbsten.analysis.code.gen.analysis.SourceChangeSet
import me.tbsten.analysis.code.gen.analysis.SourceFileId
import me.tbsten.analysis.code.gen.analysis.StandaloneAnalysisEnvironmentFactory
import me.tbsten.analysis.code.gen.enginetests.support.EngineProject
import me.tbsten.analysis.code.gen.processor.InternalAnalysisCodegenApi
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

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

private val GENERATED = SourceFileId("build/analysisCodeGen/staging/main/kotlin/a/Base.kt")

private fun AnalysisEnvironment.addBase(content: String) {
    applyChanges(SourceChangeSet(MAIN, mapOf(GENERATED to content), emptyMap(), emptySet()))
}

class PersistentAnalysisEnvironmentTest : IntegrationSpec({
    afterTest { StandaloneAnalysisEnvironmentFactory.clearPersistentSessions() }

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

    "ソースが変わった・消えた・増えたときは作り直して、新しい中身で解析する" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User : Base()")
        project.kotlin("a/Other.kt", "package a\nclass Other")
        project.kotlin("a/Base0.kt", "package a\nopen class Base")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        var previous: Any? = null

        fun run(block: (AnalysisEnvironment) -> Unit) {
            factory.create(project.model(), "main").use { env ->
                if (previous != null) env.project shouldBe env.project
                previous = env.project
                block(env)
            }
        }
        run { it.superclassOf("a.User") shouldBe "a.Base" }
        val firstProject = previous
        // 同じ入力: 同じセッション
        run { }
        previous shouldBeSameInstanceAs firstProject
        // 変更: 作り直し。上位型が変わる
        project.kotlin("a/User.kt", "package a\nclass User : Other()")
        run { it.superclassOf("a.User") shouldBe "a.Other" }
        (previous === firstProject) shouldBe false
        val afterModify = previous
        // 削除
        project.delete("a/Base0.kt")
        run { it.kotlinFiles(MAIN).map { f -> f.name } shouldBe listOf("Other.kt", "User.kt") }
        (previous === afterModify) shouldBe false
        // 追加
        project.kotlin("a/New.kt", "package a\nclass New")
        run { it.kotlinFiles(MAIN).map { f -> f.name } shouldBe listOf("New.kt", "Other.kt", "User.kt") }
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
