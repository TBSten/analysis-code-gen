@file:OptIn(InternalAnalysisCodegenApi::class)

package me.tbsten.analysis.code.gen.enginetests.ana

import com.intellij.psi.impl.source.PsiFileImpl
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import me.tbsten.analysis.code.gen.analysis.AnalysisEnvironment
import me.tbsten.analysis.code.gen.analysis.ModuleId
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
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration

// ID の無い補助テスト（MEM-03、ADR-156）。持ち越すとき直列化して手放したスタブ木が、次に借りたとき同じ中身で戻り、解析結果が変わらないこと

private val MAIN = ModuleId("main")

private fun cid(fqn: String) = ClassId(FqName(fqn.substringBeforeLast('.')), Name.identifier(fqn.substringAfterLast('.')))

private fun AnalysisEnvironment.superclassOf(className: String): String? =
    analyze(sourceModule(MAIN)) {
        (findClass(cid(className)) as KaClassSymbol)
            .superTypes
            .filterIsInstance<KaClassType>()
            .map { it.classId.asFqNameString() }
            .firstOrNull { it != "kotlin.Any" }
    }

/** いまメモリにあるスタブ木（`greenStubTree` は無いと作り直してしまう）。 */
private fun KtFile.stubTree() = (this as PsiFileImpl).derefStub()

private fun KtFile.declarationNames(): List<String?> = declarations.map { (it as? KtNamedDeclaration)?.name }

class StubCompactionTest : IntegrationSpec({
    afterTest { StandaloneAnalysisEnvironmentFactory.clearPersistentSessions() }

    "持ち越している間はスタブ木を手放し、借りると同じ中身で戻って、解析結果は変わらない" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User : Base() {\n    fun name(): String = \"x\"\n}")
        project.kotlin("a/Base.kt", "package a\nopen class Base")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()

        val first = factory.create(project.model(), "main")
        val files = first.kotlinFiles(MAIN)
        val names = files.associateWith { it.declarationNames() }
        files.forEach { it.stubTree() shouldNotBe null }
        first.superclassOf("a.User") shouldBe "a.Base"
        first.close()
        // ⭐️ 持ち越している間は、スタブ木を持たない（直列化して手放した）
        files.forEach { it.stubTree() shouldBe null }

        repeat(3) {
            factory.create(project.model(), "main").use { env ->
                env.sessionOrigin shouldBe "reused"
                env.kotlinFiles(MAIN).toList() shouldBe files.toList()
                files.forEach { f ->
                    f.stubTree() shouldNotBe null
                    f.declarationNames() shouldBe names.getValue(f)
                }
                env.superclassOf("a.User") shouldBe "a.Base"
            }
            files.forEach { it.stubTree() shouldBe null }
        }
    }

    "手放したあとで変わったファイルは、新しい中身で解析する" {
        val project = EngineProject()
        project.kotlin("a/User.kt", "package a\nclass User : Base()")
        project.kotlin("a/Base.kt", "package a\nopen class Base")
        project.kotlin("a/Root.kt", "package a\nopen class Root")
        val factory = StandaloneAnalysisEnvironmentFactory.persistent()
        factory.create(project.model(), "main").use { it.superclassOf("a.User") shouldBe "a.Base" }

        project.kotlin("a/Base.kt", "package a\nopen class Base : Root()")
        factory.create(project.model(), "main").use { env ->
            env.sessionOrigin shouldBe "updated (1 files)"
            env.superclassOf("a.User") shouldBe "a.Base"
            env.superclassOf("a.Base") shouldBe "a.Root"
        }
        factory.create(project.model(), "main").use { env ->
            env.sessionOrigin shouldBe "reused"
            env.superclassOf("a.Base") shouldBe "a.Root"
        }
    }
})
