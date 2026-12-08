// PATTERN: KIN-O-0003
// TITLE: 依存グラフを出力する（dumpGraph）
// PROCESSORS: kotlin-inject
// EXPECT: ok
// OPTIONS: me.tatarka.inject.dumpGraph=true
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。true のとき Processor の Logger にグラフを出す（Logger 出力は XD-13 が比べる）
// FILE: main/com/example/kin/graph/GraphComponent.kt
package com.example.kin.graph

import me.tatarka.inject.annotations.Component
import me.tatarka.inject.annotations.Inject
import me.tatarka.inject.annotations.Provides

@Inject
class Database(val url: String)

@Inject
class UserRepository(val database: Database)

@Inject
class OrderRepository(val database: Database, val users: UserRepository)

@Component
abstract class GraphComponent {
    abstract val orders: OrderRepository

    @Provides
    fun url(): String = "jdbc:example"
}
