/*
 * Copyright 2022 Google LLC
 * Copyright 2010-2022 JetBrains s.r.o. and Kotlin Programming Language contributors.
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
// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/main/kotlin/com/google/devtools/ksp/impl/symbol/kotlin/KSValueParameterImpl.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名のみ変更。by lazy を BridgeSlotMemo の memo / memoSequence に置き換え（MEM-03）

package me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin

import me.tbsten.analysis.code.gen.ksp.bridge.BridgeSlotMemo
import me.tbsten.analysis.code.gen.ksp.bridge.common.KSObjectCache
import me.tbsten.analysis.code.gen.ksp.bridge.common.impl.KSNameImpl
import me.tbsten.analysis.code.gen.ksp.bridge.common.lazyMemoizedSequence
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin.resolved.KSTypeReferenceResolvedImpl
import com.google.devtools.ksp.symbol.*
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.KaValueParameterSymbol
import org.jetbrains.kotlin.analysis.api.types.abbreviationOrSelf

class KSValueParameterImpl private constructor(
    private val ktValueParameterSymbol: KaValueParameterSymbol,
    override val parent: KSAnnotated,
) : KSValueParameter, BridgeSlotMemo(), Deferrable {
    override val slotCapacity: Int get() = 9

    companion object : KSObjectCache<KaValueParameterSymbol, KSValueParameterImpl>() {
        fun getCached(ktValueParameterSymbol: KaValueParameterSymbol, parent: KSAnnotated) =
            cache.getOrPut(ktValueParameterSymbol) { KSValueParameterImpl(ktValueParameterSymbol, parent) }
    }

    override val name: KSName? get() = memo(0) {
        if (origin == Origin.SYNTHETIC && parent is KSPropertySetter) {
            KSNameImpl.getCached("value")
        } else {
            KSNameImpl.getCached(ktValueParameterSymbol.name.asString())
        }
    }

    override val type: KSTypeReference get() = memo(1) {
        // TODO: avoid eager resolution by using PSI.
        // KaFirValueParameterSymbol extracts and returns the element type of a vararg.
        // That logic needs to be replicated if we resolve the PSI via
        // analyze { KtTypeReference.type }.
        KSTypeReferenceResolvedImpl.getCached(
            ktValueParameterSymbol.returnType.abbreviationOrSelf,
            this@KSValueParameterImpl
        )
    }

    override val isVararg: Boolean get() = memo(2) {
        ktValueParameterSymbol.isVararg
    }

    override val isNoInline: Boolean
        get() = ktValueParameterSymbol.isNoinline

    override val isCrossInline: Boolean
        get() = ktValueParameterSymbol.isCrossinline

    private val KaValueParameterSymbol.primaryConstructorProperty: KaPropertySymbol? get() = memo(3) {
        when (ktValueParameterSymbol.origin) {
            // ktValueParameterSymbol.generatedPrimaryConstructorProperty is always null in libraries.
            // TODO: fix in AA
            KaSymbolOrigin.LIBRARY, KaSymbolOrigin.JAVA_LIBRARY -> analyze {
                val cstr = ktValueParameterSymbol.containingDeclaration as? KaConstructorSymbol
                val cls = cstr?.containingDeclaration as? KaClassSymbol
                cls?.declaredMemberScope?.declarations?.filterIsInstance<KaPropertySymbol>()
                    ?.firstOrNull { it.name == ktValueParameterSymbol.name }
            }

            else -> ktValueParameterSymbol.generatedPrimaryConstructorProperty
        }
    }

    override val isVal: Boolean
        get() = ktValueParameterSymbol.primaryConstructorProperty?.isVal == true

    override val isVar: Boolean
        get() = ktValueParameterSymbol.primaryConstructorProperty?.isVal == false

    override val hasDefault: Boolean get() = memo(4) {
        ktValueParameterSymbol.hasDefaultValue
    }

    override val annotations: Sequence<KSAnnotation> get() = memoSequence(5) {
        ktValueParameterSymbol.annotations(parent = this)
    }

    override val origin: Origin get() = memo(6) {
        val symbolOrigin = mapAAOrigin(ktValueParameterSymbol)
        if (symbolOrigin == Origin.KOTLIN && ktValueParameterSymbol.psi == null) {
            Origin.SYNTHETIC
        } else {
            symbolOrigin
        }
    }

    override val location: Location get() = memo(7) {
        ktValueParameterSymbol.psi?.toLocation() ?: NonExistLocation
    }

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R {
        return visitor.visitValueParameter(this, data)
    }

    override fun toString(): String {
        return name?.asString() ?: "_"
    }

    override fun defer(): Restorable? {
        val other = (parent as Deferrable).defer() ?: return null
        return ktValueParameterSymbol.defer inner@{
            getCached(it, other.restore() ?: return@inner null)
        }
    }

    val generatedProperty: KSPropertyDeclaration? get() = memo(8) {
        ktValueParameterSymbol.primaryConstructorProperty?.toKSPropertyDeclaration()
    }
}
