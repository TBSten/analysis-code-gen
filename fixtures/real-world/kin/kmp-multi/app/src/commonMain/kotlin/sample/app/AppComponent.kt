package sample.app

import me.tatarka.inject.annotations.Component
import me.tatarka.inject.annotations.Provides
import sample.core.AppScope
import sample.core.Clock
import sample.core.GreetingRepository

/** kotlin-inject が InjectAppComponent と `AppComponent::class.create(...)` を作る。型と @Scope は :core にある。 */
@AppScope
@Component
abstract class AppComponent(
    private val fixedTime: Long,
) {
    abstract val useCase: GreetingUseCase

    abstract val repository: GreetingRepository

    @Provides
    fun clock(): Clock = Clock { fixedTime }
}
