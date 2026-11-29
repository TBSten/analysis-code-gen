package sample.hilt.lib

/** :lib が持つ依存。@InstallIn のモジュールを通して :app の Hilt のグラフに集約される。 */
fun interface Greeter {
    fun greet(name: String): String
}
