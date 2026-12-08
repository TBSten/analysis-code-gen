// PATTERN: DAG-O-0001
// TITLE: Component・Module・コンストラクタ注入・@BindsInstance の Factory（fastInit）
// PROCESSORS: dagger
// EXPECT: ok
// OPTIONS: dagger.fastInit=enabled
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。fastInit=enabled のとき Component の実装が軽量な形で生成される
// FILE: main/com/example/dag/basic/AppComponent.kt
package com.example.dag.basic

import dagger.BindsInstance
import dagger.Component
import dagger.Module
import dagger.Provides
import javax.inject.Inject
import javax.inject.Singleton

fun interface Clock {
    fun now(): Long
}

@Module
object AppModule {
    @Provides
    fun clock(fixedTime: Long): Clock = Clock { fixedTime }
}

@Singleton
class GreetingRepository @Inject constructor(private val clock: Clock) {
    fun greeting(name: String): String = "Hello, $name at ${clock.now()}"
}

class GreetingUseCase @Inject constructor(val repository: GreetingRepository)

@Singleton
@Component(modules = [AppModule::class])
interface AppComponent {
    val useCase: GreetingUseCase

    @Component.Factory
    interface Factory {
        fun create(@BindsInstance fixedTime: Long): AppComponent
    }
}
