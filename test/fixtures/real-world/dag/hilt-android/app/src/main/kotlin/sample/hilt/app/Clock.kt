package sample.hilt.app

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

fun interface Clock {
    fun now(): Long
}

/** :app の @InstallIn モジュール。固定の時刻を返す。 */
@Module
@InstallIn(SingletonComponent::class)
object ClockModule {
    @Provides
    fun clock(): Clock = Clock { 1_700_000_000L }
}
