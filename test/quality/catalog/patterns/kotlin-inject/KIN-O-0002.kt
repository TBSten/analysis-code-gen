// PATTERN: KIN-O-0002
// TITLE: javax.inject のアノテーションで注入する（enableJavaxAnnotations）
// PROCESSORS: kotlin-inject
// EXPECT: ok
// OPTIONS: me.tatarka.inject.enableJavaxAnnotations=true
// ORIGIN: own
// STATUS: candidate
// NOTE: オプションが効く入力。false のとき @javax.inject.Inject を注入の目印として読まない
// FILE: main/com/example/kin/javax/JavaxComponent.kt
package com.example.kin.javax

import me.tatarka.inject.annotations.Component
import me.tatarka.inject.annotations.Provides
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class Repository @Inject constructor(@Named("endpoint") val endpoint: String)

class Service @Inject constructor(val repository: Repository)

@Singleton
@Component
abstract class JavaxComponent {
    abstract val service: Service

    @Provides
    @Named("endpoint")
    fun endpoint(): String = "https://example.com"
}
