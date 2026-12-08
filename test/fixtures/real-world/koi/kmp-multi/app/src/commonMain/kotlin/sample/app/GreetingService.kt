package sample.app

import org.koin.core.annotation.Factory
import sample.data.UserRepository

/** :data の UserRepository を注入する。 */
@Factory
class GreetingService(
    val repository: UserRepository,
) {
    fun greet(id: Int): String = "Hello, ${repository.nameOf(id)}"
}
