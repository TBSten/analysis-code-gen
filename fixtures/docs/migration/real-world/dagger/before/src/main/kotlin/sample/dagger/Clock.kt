package sample.dagger

/** 時刻の取得元。AppModule の @Provides で実装を渡す。 */
fun interface Clock {
    fun now(): Long
}
