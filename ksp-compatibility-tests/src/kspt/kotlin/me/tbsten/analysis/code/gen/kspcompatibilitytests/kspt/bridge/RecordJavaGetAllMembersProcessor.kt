/*
 * Copyright 2020 Google LLC
 * Copyright 2010-2020 JetBrains s.r.o. and Kotlin Programming Language contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/test/kotlin/com/google/devtools/ksp/processor/RecordJavaGetAllMembersProcessor.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: Bridge 用。パッケージを kspt.bridge にし、KSP2 の実装型（com.google.devtools.ksp.impl.*）の import を Bridge の同名の型へ替えた（ADR-078）。処理は上流のまま

package me.tbsten.analysis.code.gen.kspcompatibilitytests.kspt.bridge

import com.google.devtools.ksp.ApiFeatures
import com.google.devtools.ksp.processor.AbstractTestProcessor
import me.tbsten.analysis.code.gen.ksp.bridge.impl.ResolverAAImpl
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.*

class RecordJavaGetAllMembersProcessor(override val apiFeatures: ApiFeatures) : AbstractTestProcessor() {
    val results = mutableListOf<String>()

    override fun toResult(): List<String> {
        val finalResult = mutableListOf(results[0])
        finalResult.addAll(results.subList(1, results.size).sorted())
        return finalResult
    }

    override fun process(resolver: Resolver): List<KSAnnotated> {
        resolver.getAllFiles().forEach {
            if (it.fileName == "A.kt") {
                val c =
                    it.declarations.single {
                        it is KSClassDeclaration && it.simpleName.asString() == "A"
                    } as KSClassDeclaration
                c.getAllFunctions()
                c.getAllProperties()
            }
        }

        val m =
            when (resolver) {
                is ResolverAAImpl -> resolver.incrementalContext.dumpLookupRecords().toSortedMap()
                else -> throw IllegalStateException("Unknown Resolver: $resolver")
            }
        m.forEach { symbol, files ->
            files.filter { it.endsWith(".java") }.sorted().forEach {
                val fn = it.substringAfterLast("java-sources/")
                results.add("$symbol: $fn")
            }
        }
        return emptyList()
    }
}
