package sample.hilt.lib

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** :lib の @InstallIn モジュール。:lib のコンパイルで hilt_aggregated_deps に記録され、:app のグラフに入る。 */
@Module
@InstallIn(SingletonComponent::class)
object GreeterModule {
    @Provides
    fun greeter(): Greeter = Greeter { name -> "Hello, $name!" }
}
