package sample.moshi

import com.squareup.moshi.Moshi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Processor のオプション（moshi.generateProguardRules=false）を渡しても、生成された JsonAdapter は同じように動く。
// proguard ルールが作られていないことは、クラスパスにルールのリソースが無いことで見る（K・B・N で同じテストが通る）
class MoshiOptionsTest {
    private val adapter = Moshi.Builder().build().adapter(Person::class.java)

    @Test
    fun usesGeneratedAdapter() {
        assertTrue(adapter.toString().contains("GeneratedJsonAdapter(Person)"), adapter.toString())
    }

    @Test
    fun roundTrip() {
        val person = Person(name = "Alice", age = 20, address = Address(city = "Tokyo", zip = null), tags = listOf("a"))
        assertEquals(person, adapter.fromJson(adapter.toJson(person)))
    }

    @Test
    fun doesNotGenerateProguardRules() {
        val loader = Person::class.java.classLoader
        assertNull(loader.getResource("META-INF/proguard/moshi-sample.moshi.Person.pro"))
        assertNull(loader.getResource("META-INF/proguard/moshi-sample.moshi.Address.pro"))
    }
}
