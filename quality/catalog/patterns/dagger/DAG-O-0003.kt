// PATTERN: DAG-O-0003
// TITLE: Subcomponent を親から作る（useBindingGraphFix）
// PROCESSORS: dagger
// EXPECT: ok
// OPTIONS: dagger.useBindingGraphFix=enabled
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。useBindingGraphFix=enabled のとき束縛グラフの検証を修正版で行う
// FILE: main/com/example/dag/sub/SubComponents.kt
package com.example.dag.sub

import dagger.BindsInstance
import dagger.Component
import dagger.Module
import dagger.Provides
import dagger.Subcomponent
import javax.inject.Inject
import javax.inject.Scope
import javax.inject.Singleton

@Scope
@Retention(AnnotationRetention.RUNTIME)
annotation class SessionScope

class Config @Inject constructor()

@SessionScope
class Session @Inject constructor(val config: Config, val userId: String)

@Module(subcomponents = [SessionComponent::class])
object ParentModule

@Singleton
@Component(modules = [ParentModule::class])
interface ParentComponent {
    fun sessionBuilder(): SessionComponent.Builder
}

@SessionScope
@Subcomponent
interface SessionComponent {
    val session: Session

    @Subcomponent.Builder
    interface Builder {
        fun userId(@BindsInstance userId: String): Builder

        fun build(): SessionComponent
    }
}
