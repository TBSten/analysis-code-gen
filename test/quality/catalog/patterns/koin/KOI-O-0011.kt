// PATTERN: KOI-O-0011
// TITLE: 名前つきスコープ・型スコープ・スコープの型（ViewModelScope）
// PROCESSORS: koin
// EXPECT: ok
// ORIGIN: own
// STATUS: verified
// FILE: shared/commonMain/com/example/scope/Scopes.kt
package com.example.scope

import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module
import org.koin.core.annotation.Scope
import org.koin.core.annotation.Scoped
import org.koin.core.annotation.ViewModelScope

class Session

@Scope(Session::class)
class SessionCache

@Scope(name = "checkout")
@Scoped
class Cart

@ViewModelScope
class ScreenState

@Module
@ComponentScan
class ScopeModule
// FILE: shared/jvmMain/com/example/scope/JvmScopes.kt
package com.example.scope

object JvmScopes {
    const val PLATFORM = "jvm"
}
