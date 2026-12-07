// PATTERN: KIN-O-0001
// TITLE: コンポーネントに companion を置き、コンパニオン拡張の生成（generateCompanionExtensions）で作る
// PROCESSORS: kotlin-inject
// EXPECT: ok
// OPTIONS: me.tatarka.inject.generateCompanionExtensions=true
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。true のとき AppComponent.Companion.create(...) が生成され、false のとき生成されない
// FILE: main/com/example/kin/companion/AppComponent.kt
package com.example.kin.companion

import me.tatarka.inject.annotations.Component
import me.tatarka.inject.annotations.Inject
import me.tatarka.inject.annotations.Provides
import me.tatarka.inject.annotations.Scope

@Scope
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER)
annotation class AppScope

fun interface Clock {
    fun now(): Long
}

@AppScope
@Inject
class GreetingRepository(private val clock: Clock) {
    fun greeting(name: String): String = "Hello, $name at ${clock.now()}"
}

@Inject
class GreetingUseCase(val repository: GreetingRepository)

@AppScope
@Component
abstract class AppComponent(private val fixedTime: Long) {
    abstract val useCase: GreetingUseCase

    @Provides
    fun clock(): Clock = Clock { fixedTime }

    companion object
}
