package sample.hilt.app

import sample.hilt.lib.Greeter
import javax.inject.Inject

/** :lib の Greeter と :app の Clock の両方を注入で受ける。 */
class GreetingUseCase
    @Inject
    constructor(
        private val greeter: Greeter,
        private val clock: Clock,
    ) {
        fun message(name: String): String = "${greeter.greet(name)} (at ${clock.now()})"
    }
