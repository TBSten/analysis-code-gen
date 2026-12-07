package sample.app

import me.tatarka.inject.annotations.Inject
import sample.core.GreetingRepository

/** 毎回新しく作られる。 */
@Inject
class GreetingUseCase(
    val repository: GreetingRepository,
) {
    operator fun invoke(name: String): String = repository.greeting(name)
}
