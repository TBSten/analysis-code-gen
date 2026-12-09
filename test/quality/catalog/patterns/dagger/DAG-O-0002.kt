// PATTERN: DAG-O-0002
// TITLE: @Binds・@IntoSet・@Named・Lazy / Provider で束ねる（formatGeneratedSource）
// PROCESSORS: dagger
// EXPECT: ok
// OPTIONS: dagger.formatGeneratedSource=disabled
// ORIGIN: own
// STATUS: verified
// CONFLICTS: koin
// NOTE: オプションが効く入力。formatGeneratedSource=disabled のとき生成された Java の整形をしない。Koin も javax.inject の @Inject を定義の目印として読み、Dagger 向けの入力（Lazy・Component）から Koin の定義を生成して、生成物のコンパイルが落ちる（Cannot infer type for type parameter 'T'。同じ組に入れない）
// FILE: main/com/example/dag/binds/BindsComponent.kt
package com.example.dag.binds

import dagger.Binds
import dagger.Component
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Provider

interface Greeter {
    fun greet(): String
}

class EnglishGreeter @Inject constructor() : Greeter {
    override fun greet(): String = "Hello"
}

@Module
abstract class GreeterModule {
    @Binds
    abstract fun greeter(impl: EnglishGreeter): Greeter

    companion object {
        @Provides
        @IntoSet
        fun first(): String = "first"

        @Provides
        @IntoSet
        fun second(): String = "second"

        @Provides
        @Named("version")
        fun version(): Int = 3
    }
}

class Consumer @Inject constructor(
    val lazyGreeter: Lazy<Greeter>,
    val greeters: Provider<Greeter>,
    val tags: Set<String>,
    @Named("version") val version: Int,
)

@Component(modules = [GreeterModule::class])
interface BindsComponent {
    fun consumer(): Consumer
}
