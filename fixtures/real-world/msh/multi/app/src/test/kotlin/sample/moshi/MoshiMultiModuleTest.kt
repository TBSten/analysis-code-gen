package sample.moshi

import com.squareup.moshi.Moshi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// :core の Address と :app の Person は別のモジュールで、それぞれのモジュールの Processor が adapter を作る。
// :app の Person の adapter が、:core の Address の adapter を実行時に見つけて入れ子を往復させる（K・B・N で同じテストが通る）
class MoshiMultiModuleTest {
    private val moshi = Moshi.Builder().build()

    @Test
    fun eachModuleHasItsGeneratedAdapter() {
        assertTrue(moshi.adapter(Person::class.java).toString().contains("GeneratedJsonAdapter(Person)"))
        assertTrue(moshi.adapter(Address::class.java).toString().contains("GeneratedJsonAdapter(Address)"))
    }

    @Test
    fun roundTripAcrossModules() {
        val adapter = moshi.adapter(Person::class.java)
        val person = Person(name = "Alice", age = 20, address = Address(city = "Tokyo", zip = "100"), tags = listOf("a", "b"))
        val json = adapter.toJson(person)
        assertEquals(person, adapter.fromJson(json))
        assertTrue(json.contains("\"city\":\"Tokyo\""), json)
    }
}
