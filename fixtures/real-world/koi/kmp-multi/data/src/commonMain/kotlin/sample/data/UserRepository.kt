package sample.data

import org.koin.core.annotation.Single

/** アプリ全体で 1 つ。 */
@Single
class UserRepository {
    fun nameOf(id: Int): String = "user-$id"
}
