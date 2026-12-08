/*
 * Copyright 2017-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/generator/Templates.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin

internal val MODULE_FOOTER = "}"

internal val DEFAULT_MODULE_FOOTER = """
    }
    public val defaultModule : org.koin.core.module.Module get() = _defaultModule
    public fun org.koin.core.KoinApplication.defaultModule(): org.koin.core.KoinApplication = modules(defaultModule)
""".trimIndent()

// ⭐️ 生成先パッケージはラウンドごとに変わるので、val ではなく get() で読む
internal val MODULE_HEADER get() = """
    package ${GenerationConfig.getGenerationPath()}
    
    import org.koin.core.module.Module
    import org.koin.dsl.*
""".trimIndent()

internal val APP_HEADER get() = """
    package ${GenerationConfig.getGenerationPath()}
    
    import org.koin.core.module.KoinApplicationDslMarker
    import org.koin.core.KoinApplication
    import org.koin.mp.KoinPlatformTools
    import org.koin.core.module.Module
    import org.koin.dsl.*
""".trimIndent()

