package sample.dagger

import javax.inject.Inject
import javax.inject.Singleton

/** コンストラクタ注入。AppComponent の中で 1 つだけ作られる（@Singleton）。 */
@Singleton
class GreetingRepository
    @Inject
    constructor(
        private val clock: Clock,
    ) {
        fun greeting(name: String): String = "Hello, $name at ${clock.now()}"
    }
