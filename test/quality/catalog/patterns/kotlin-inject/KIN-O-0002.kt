// PATTERN: KIN-O-0002
// TITLE: javax.inject のアノテーションで注入する（enableJavaxAnnotations）
// PROCESSORS: kotlin-inject
// EXPECT: ok
// OPTIONS: me.tatarka.inject.enableJavaxAnnotations=true
// ORIGIN: own
// STATUS: verified
// CONFLICTS: koin
// NOTE: オプションが効く入力。false のとき @javax.inject.Inject を注入の目印として読まない。Koin も javax.inject の @Singleton を定義の目印として読むので、abstract な Component に付けると Koin が "Cannot create an instance of an abstract class" で落ちる（同じ組に入れない）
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
