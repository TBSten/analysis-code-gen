// PATTERN: KIN-O-0004
// TITLE: 親子のコンポーネント・マルチバインディング（IntoSet）・Assisted 注入
// PROCESSORS: kotlin-inject
// EXPECT: ok
// ORIGIN: own
// STATUS: candidate
// FILE: main/com/example/kin/nested/NestedComponents.kt
package com.example.kin.nested

import me.tatarka.inject.annotations.Assisted
import me.tatarka.inject.annotations.Component
import me.tatarka.inject.annotations.Inject
import me.tatarka.inject.annotations.IntoSet
import me.tatarka.inject.annotations.Provides

interface Plugin {
    val name: String
}

class Logger(val prefix: String)

@Component
abstract class ParentComponent {
    @Provides
    fun logger(): Logger = Logger("parent")

    @Provides
    @IntoSet
    fun plugin(): Plugin = object : Plugin {
        override val name = "base"
    }
}

@Inject
class Session(@Assisted val userId: String, val logger: Logger)

typealias SessionFactory = (String) -> Session

@Component
abstract class ChildComponent(@Component val parent: ParentComponent) {
    abstract val plugins: Set<Plugin>
    abstract val sessionFactory: SessionFactory

    @Provides
    @IntoSet
    fun extra(): Plugin = object : Plugin {
        override val name = "extra"
    }
}
