package sample.inject

import me.tatarka.inject.annotations.Component
import me.tatarka.inject.annotations.KmpComponentCreate
import me.tatarka.inject.annotations.Provides

/** kotlin-inject がターゲットごとに InjectAppComponent と `AppComponent.create(...)` の actual を作る。 */
@AppScope
@Component
abstract class AppComponent(
    private val fixedTime: Long,
) {
    abstract val useCase: GreetingUseCase

    abstract val repository: GreetingRepository

    @Provides
    fun clock(): Clock = Clock { fixedTime }

    companion object
}

@KmpComponentCreate
expect fun AppComponent.Companion.create(fixedTime: Long): AppComponent
