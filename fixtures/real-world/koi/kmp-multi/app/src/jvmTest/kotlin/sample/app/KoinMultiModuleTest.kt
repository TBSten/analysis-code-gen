package sample.app

import org.koin.dsl.koinApplication
import org.koin.ksp.generated.module
import sample.data.UserRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

// :app の AppModule が :data の DataModule を取り込み、両方の定義を解決する実行時テスト。K・B・N で同じテストが通る（ADR-037）
class KoinMultiModuleTest {
    private val koin = koinApplication { modules(AppModule().module) }.koin

    @Test
    fun resolvesDefinitionsOfBothModules() {
        assertEquals("Hello, user-7", koin.get<GreetingService>().greet(7))
    }

    @Test
    fun includedSingleIsSharedAndFactoryIsNew() {
        assertSame(koin.get<UserRepository>(), koin.get<GreetingService>().repository)
        assertNotSame(koin.get<GreetingService>(), koin.get<GreetingService>())
    }
}
