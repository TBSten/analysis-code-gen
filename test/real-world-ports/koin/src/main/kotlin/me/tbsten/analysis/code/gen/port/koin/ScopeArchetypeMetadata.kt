/*
 * Copyright 2017-present the original author or authors.
 * （上流のファイルにヘッダが無いため、InsertKoinIO/koin-annotations の LICENSE に基づき追記）
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
// Ported-From: InsertKoinIO/koin-annotations@1d4c1af21faaccdfef0c433e49ee40d9b013e7f9:projects/koin-ksp-compiler/src/jvmMain/kotlin/org/koin/compiler/metadata/ScopeArchetypeMetadata.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。KSP の型を Native 用の値（KoinModel.kt）に置き換え、トップレベルの宣言を internal にした
package me.tbsten.analysis.code.gen.port.koin


internal val VIEWMODEL_SCOPE_ARCHETYPE = DefinitionClassAnnotation("viewModelScope", "org.koin.viewmodel.scope.viewModelScope", "org.koin.core.annotation.ViewModelScope")
internal val ACTIVITY_SCOPE_ARCHETYPE = DefinitionClassAnnotation("activityScope", "org.koin.androidx.scope.dsl.activityScope", "org.koin.android.annotation.ActivityScope")
internal val ACTIVITY_RETAINED_SCOPE_ARCHETYPE = DefinitionClassAnnotation("activityRetainedScope", "org.koin.androidx.scope.dsl.activityRetainedScope", "org.koin.android.annotation.ActivityRetainedScope")
internal val FRAGMENT_SCOPE_ARCHETYPE = DefinitionClassAnnotation("fragmentScope", "org.koin.androidx.scope.dsl.fragmentScope", "org.koin.android.annotation.FragmentScope")

internal val SCOPE_ARCHETYPES_LIST = listOf(VIEWMODEL_SCOPE_ARCHETYPE,ACTIVITY_SCOPE_ARCHETYPE,ACTIVITY_RETAINED_SCOPE_ARCHETYPE,FRAGMENT_SCOPE_ARCHETYPE)
internal val SCOPE_ARCHETYPES_LIST_NAMES = SCOPE_ARCHETYPES_LIST.map { it.annotationSimpleName!! }
internal val SCOPE_ARCHETYPES_MAP = SCOPE_ARCHETYPES_LIST.associate { it.annotationSimpleName!! to it }