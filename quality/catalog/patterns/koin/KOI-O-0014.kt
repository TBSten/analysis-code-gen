// PATTERN: KOI-O-0014
// TITLE: 明示的な binds・Lazy・List による複数取得・createdAtStart
// PROCESSORS: koin
// EXPECT: ok
// ORIGIN: own
// STATUS: verified
// NOTE: Lazy を注入する Koin の生成コードは、同じプロセス内の K（kct の JVM ターゲット 1.8）では koin-core の inline 関数（JVM 11）を読めず落ちるので、KMP の配置にして Gradle のビルドで確かめる
// FILE: shared/commonMain/com/example/binds/Plugins.kt
package com.example.binds

import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Module
import org.koin.core.annotation.Single

interface Plugin
interface Named

@Single(binds = [Plugin::class, Named::class])
class AuthPlugin : Plugin, Named

@Single(binds = [Plugin::class], createdAtStart = true)
class MetricsPlugin : Plugin

@Single
class PluginHost(private val plugins: List<Plugin>, private val auth: Lazy<AuthPlugin>)

@Module
@ComponentScan
class BindsModule
// FILE: shared/jvmMain/com/example/binds/JvmPlatform.kt
package com.example.binds

object JvmPlatform {
    const val NAME = "jvm"
}
