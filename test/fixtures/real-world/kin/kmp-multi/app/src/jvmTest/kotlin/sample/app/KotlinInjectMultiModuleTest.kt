package sample.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

// :app の AppComponent が :core の @Inject の型と @Scope を使い、依存を解決する実行時テスト。K・B・N で同じテストが通る（ADR-037）
class KotlinInjectMultiModuleTest {
    private val component = AppComponent::class.create(42L)

    @Test
    fun resolvesConstructorInjectionAcrossModules() {
        assertEquals("Hello, Alice at 42", component.useCase("Alice"))
    }

    @Test
    fun scopeOfAnotherModuleSharesTheInstance() {
        assertSame(component.repository, component.useCase.repository)
    }

    @Test
    fun unscopedInstanceIsCreatedEachTime() {
        assertNotSame(component.useCase, component.useCase)
    }
}
