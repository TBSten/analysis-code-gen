package sample.dagger

import dagger.Module
import dagger.Provides

/** Clock を、Component を作るときに渡された時刻から作る。 */
@Module
object AppModule {
    @Provides
    fun clock(fixedTime: Long): Clock = Clock { fixedTime }
}
