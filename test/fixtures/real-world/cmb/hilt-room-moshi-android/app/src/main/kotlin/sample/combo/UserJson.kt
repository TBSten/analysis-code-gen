package sample.combo

import com.squareup.moshi.JsonClass

/** Moshi が UserJsonJsonAdapter を作る（Moshi の生成）。 */
@JsonClass(generateAdapter = true)
data class UserJson(
    val name: String,
    val age: Int,
)
