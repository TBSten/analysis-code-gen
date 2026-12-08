package sample.core

/** 時刻の取得元。:app の Component の @Provides で実装を渡す。 */
fun interface Clock {
    fun now(): Long
}
