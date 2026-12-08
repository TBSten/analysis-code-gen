package sample.hilt.app

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** テストが Application の Singleton コンポーネントから注入済みのオブジェクトを取り出すための入口。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface AppEntryPoint {
    fun greetingUseCase(): GreetingUseCase
}
