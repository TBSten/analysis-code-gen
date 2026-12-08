package sample.dagger

import javax.inject.Inject

/** 毎回新しく作られる。 */
class GreetingUseCase
    @Inject
    constructor(
        val repository: GreetingRepository,
    ) {
        operator fun invoke(name: String): String = repository.greeting(name)
    }
