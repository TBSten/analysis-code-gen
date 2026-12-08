package sample.dagger

import dagger.BindsInstance
import dagger.Component
import javax.inject.Singleton

/** Dagger が DaggerAppComponent を作る。 */
@Singleton
@Component(modules = [AppModule::class])
interface AppComponent {
    val useCase: GreetingUseCase

    val repository: GreetingRepository

    @Component.Factory
    interface Factory {
        fun create(
            @BindsInstance fixedTime: Long,
        ): AppComponent
    }
}
