package sample.combo

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import javax.inject.Inject

/** Hilt が Dao と Moshi を注入し、JSON と DB の間を橋渡しする。3 つの Processor の生成物がすべて動く。 */
class UserRepository
    @Inject
    constructor(
        private val dao: UserDao,
        private val moshi: Moshi,
    ) {
        private val adapter = moshi.adapter<List<UserJson>>(Types.newParameterizedType(List::class.java, UserJson::class.java))

        fun importJson(json: String) {
            adapter.fromJson(json).orEmpty().forEach { dao.insert(User(name = it.name, age = it.age)) }
        }

        fun exportJson(): String = adapter.toJson(dao.all().map { UserJson(it.name, it.age) })
    }
