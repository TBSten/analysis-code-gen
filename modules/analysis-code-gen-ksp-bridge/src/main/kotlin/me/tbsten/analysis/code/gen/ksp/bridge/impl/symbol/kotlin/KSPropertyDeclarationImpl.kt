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
// Ported-From: google/ksp@a3aaaabae570bae3ab4b84e72385483a14ab4498:kotlin-analysis-api/src/main/kotlin/com/google/devtools/ksp/impl/symbol/kotlin/KSPropertyDeclarationImpl.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名を変更。@delegate: の注釈を AA 2.4.21 でも拾えるよう useSiteTargetOrSource で読む（ADR-064）。by lazy を BridgeSlotMemo の memo / memoSequence に置き換え（MEM-03）

@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin

import me.tbsten.analysis.code.gen.ksp.bridge.BridgeSlotMemo
import me.tbsten.analysis.code.gen.ksp.bridge.useSiteTargetOrSource
import me.tbsten.analysis.code.gen.ksp.bridge.InternalKSPException
import com.google.devtools.ksp.closestClassDeclaration
import me.tbsten.analysis.code.gen.ksp.bridge.common.KSObjectCache
import me.tbsten.analysis.code.gen.ksp.bridge.common.impl.KSNameImpl
import me.tbsten.analysis.code.gen.ksp.bridge.common.lazyMemoizedSequence
import me.tbsten.analysis.code.gen.ksp.bridge.impl.ResolverAAImpl
import me.tbsten.analysis.code.gen.ksp.bridge.impl.recordLookupForPropertyOrMethod
import me.tbsten.analysis.code.gen.ksp.bridge.impl.recordLookupWithSupertypes
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin.resolved.KSAnnotationResolvedImpl
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin.resolved.KSTypeReferenceResolvedImpl
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.kotlin.synthetic.KSSyntheticJavaBackingFieldImpl
import me.tbsten.analysis.code.gen.ksp.bridge.impl.symbol.util.BinaryClassInfoCache
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSBackingField
import com.google.devtools.ksp.symbol.KSContextParameter
import com.google.devtools.ksp.symbol.KSExpectActual
import com.google.devtools.ksp.symbol.KSName
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSPropertyGetter
import com.google.devtools.ksp.symbol.KSPropertySetter
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeReference
import com.google.devtools.ksp.symbol.KSVisitor
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Origin
import com.intellij.psi.PsiClass
import org.jetbrains.kotlin.analysis.api.KaConstantInitializerValue
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.fir.symbols.KaFirKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaKotlinPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolVisibility
import org.jetbrains.kotlin.analysis.api.symbols.KaSyntheticJavaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.contextParameters
import org.jetbrains.kotlin.analysis.api.symbols.receiverType
import org.jetbrains.kotlin.analysis.api.types.abbreviationOrSelf
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget
import org.jetbrains.kotlin.load.kotlin.JvmPackagePartSource
import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinarySourceElement
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.descriptors.annotations.AnnotationUseSiteTarget.PROPERTY_DELEGATE_FIELD as KaDelegateTarget

class KSPropertyDeclarationImpl private constructor(internal val ktPropertySymbol: KaPropertySymbol) :
    KSPropertyDeclaration,
    AbstractKSDeclarationImpl(),
    KSExpectActual by KSExpectActualImpl(ktPropertySymbol) {
    override val ktDeclarationSymbol get() = ktPropertySymbol
    override val slotCapacity: Int get() = 21

    companion object : KSObjectCache<KaPropertySymbol, KSPropertyDeclarationImpl>() {
        fun getCached(ktPropertySymbol: KaPropertySymbol) =
            cache.getOrPut(ktPropertySymbol) { KSPropertyDeclarationImpl(ktPropertySymbol) }
    }

    override val originalAnnotations: Sequence<KSAnnotation>
        get() = annotations

    /**
     * Cache for [annotations] if backing fields are disabled.
     */
    private val annotationsCacheCurrent: Sequence<KSAnnotation> get() = memoSequence(10) {
        ktPropertySymbol.annotations.asSequence()
            .filter { !it.isUseSiteTargetAnnotation() }
            .map { KSAnnotationResolvedImpl.getCached(it, this, definitionOrigin) }
            .plus(
                // TODO: optimize for psi
                ktPropertySymbol.backingFieldSymbol?.annotations?.map {
                    KSAnnotationResolvedImpl.getCached(it, this@KSPropertyDeclarationImpl, definitionOrigin)
                } ?: emptyList()
            )
    }

    /**
     * Cache for [annotations] if backing fields are enabled.
     */
    private val annotationsCacheNext: Sequence<KSAnnotation> get() = memoSequence(11) {
        ktPropertySymbol.annotations.asSequence()
            .plus(
                // Handle delegate use-site target
                ktPropertySymbol.backingFieldSymbol?.annotations
                    ?.filter { it.useSiteTargetOrSource() == KaDelegateTarget }
                    ?.asSequence()
                    ?: emptySequence()
            )
            .map { KSAnnotationResolvedImpl.getCached(it, this, definitionOrigin) }
    }
    override val annotations: Sequence<KSAnnotation>
        get() =
            if (ResolverAAImpl.instance.currentApiFeatures.enableBackingFields)
                annotationsCacheNext
            else
                annotationsCacheCurrent

    override val getter: KSPropertyGetter? get() = memo(12) {
        if (ktPropertySymbol.psi is PsiClass) {
            null
        } else {
            ktPropertySymbol.getter?.let { KSPropertyGetterImpl.getCached(this, it) }
        }
    }

    override val setter: KSPropertySetter? get() = memo(13) {
        if (ktPropertySymbol.psi is PsiClass) {
            null
        } else {
            ktPropertySymbol.setter?.let { KSPropertySetterImpl.getCached(this, it) }
        }
    }

    override val extensionReceiver: KSTypeReference? get() = memo(14) {
        (ktPropertySymbol.psiIfSource() as? KtProperty)?.receiverTypeReference
            ?.let {
                // receivers are modeled as parameter in AA therefore annotations are stored in
                // the corresponding receiver parameter, need to pass it to the `KSTypeReferenceImpl`
                KSTypeReferenceImpl.getCached(
                    it,
                    this,
                    ktPropertySymbol.receiverParameter?.annotations ?: emptyList()
                )
            }
            ?: ktPropertySymbol.receiverType?.abbreviationOrSelf?.let {
                KSTypeReferenceResolvedImpl.getCached(
                    it,
                    this@KSPropertyDeclarationImpl,
                    -1,
                    ktPropertySymbol.receiverParameter?.annotations ?: emptyList()
                )
            }
    }

    /**
     * Cache for [contextParameters] if new features are enabled.
     */
    @OptIn(KaExperimentalApi::class)
    private val contextParametersCache: List<KSContextParameter> get() = memo(15) {
        ktPropertySymbol.contextParameters.map { KSContextParameterImpl.getCached(it, this) }
    }

    override val contextParameters: List<KSContextParameter>
        get() =
            if (ResolverAAImpl.instance.currentApiFeatures.enableContextParameters)
                contextParametersCache
            else
                emptyList()

    override val type: KSTypeReference get() = memo(16) {
        (ktPropertySymbol.psiIfSource() as? KtProperty)?.typeReference?.let { KSTypeReferenceImpl.getCached(it, this) }
            ?: KSTypeReferenceResolvedImpl.getCached(
                ktPropertySymbol.returnType.abbreviationOrSelf,
                this@KSPropertyDeclarationImpl
            )
    }

    override val isMutable: Boolean get() = memo(17) {
        !ktPropertySymbol.isVal
    }

    @OptIn(KaExperimentalApi::class)
    override val hasBackingField: Boolean get() = memo(18) {
        if (origin == Origin.KOTLIN_LIB || origin == Origin.JAVA_LIB) {
            when {
                ktPropertySymbol.receiverParameter != null -> false
                ktPropertySymbol.initializer is KaConstantInitializerValue -> true
                (ktPropertySymbol as? KaKotlinPropertySymbol)?.isLateInit == true -> true
                ktPropertySymbol.modality == KaSymbolModality.ABSTRACT -> false
                else -> {
                    if (!ResolverAAImpl.instance.isJvm)
                        return@memo ktPropertySymbol.hasBackingField
                    val classId = when (
                        val containerSource =
                            (ktPropertySymbol as? KaFirKotlinPropertySymbol<*>)?.firSymbol?.containerSource
                    ) {
                        is JvmPackagePartSource -> containerSource.classId
                        is KotlinJvmBinarySourceElement -> containerSource.binaryClass.classId
                        else -> null
                    } ?: return@memo ktPropertySymbol.hasBackingField
                    val fileManager = ResolverAAImpl.instance.javaFileManager
                    BinaryClassInfoCache.getCached(classId, fileManager)
                        ?.fieldAccFlags?.containsKey(simpleName.asString()) ?: ktPropertySymbol.hasBackingField
                }
            }
        } else {
            ktPropertySymbol.hasBackingField
        }
    }

    private val backingFieldCache: KSBackingField? get() = memo(19) {
        if (hasBackingField) {
            when (ktPropertySymbol) {
                is KaKotlinPropertySymbol ->
                    ktPropertySymbol.backingFieldSymbol
                        ?.let { KSBackingFieldImpl.getCached(it) }
                        ?: throw InternalKSPException(
                            buildString {
                                append("Unexpected null backing field symbol for property ")
                                append(qualifiedName?.asString() ?: simpleName.asString())
                            },
                            location,
                            ktPropertySymbol.javaClass
                        )

                is KaSyntheticJavaPropertySymbol -> {
                    // Kotlin calling into a synthetic Java method.
                    KSSyntheticJavaBackingFieldImpl.getCached(ktPropertySymbol)
                }
            }
        } else {
            null
        }
    }

    override val backingField: KSBackingField?
        get() =
            if (ResolverAAImpl.instance.currentApiFeatures.enableBackingFields)
                backingFieldCache
            else
                null

    override fun isDelegated(): Boolean {
        return ktPropertySymbol.isDelegatedProperty
    }

    override fun findOverridee(): KSPropertyDeclaration? {
        closestClassDeclaration()?.asStarProjectedType()?.let {
            recordLookupWithSupertypes((it as KSTypeImpl).type)
        }
        recordLookupForPropertyOrMethod(this)
        return analyze {
            ktPropertySymbol.directlyOverriddenSymbols.firstOrNull()
                ?.fakeOverrideOriginal?.toKSDeclaration() as? KSPropertyDeclaration
        }?.also { recordLookupForPropertyOrMethod(it) }
    }

    override fun asMemberOf(containing: KSType): KSType {
        return ResolverAAImpl.instance.computeAsMemberOf(this, containing)
    }

    override val qualifiedName: KSName? get() = memo(20) {
        ktPropertySymbol.callableId?.asSingleFqName()?.asString()?.let { KSNameImpl.getCached(it) }
    }

    override fun <D, R> accept(visitor: KSVisitor<D, R>, data: D): R {
        return visitor.visitPropertyDeclaration(this, data)
    }

    override fun defer(): Restorable {
        return ktPropertySymbol.defer(::getCached)
    }
}

internal fun KaAnnotation.isUseSiteTargetAnnotation(): Boolean {
    return this.useSiteTarget?.let {
        it == AnnotationUseSiteTarget.PROPERTY_GETTER ||
            it == AnnotationUseSiteTarget.PROPERTY_SETTER ||
            it == AnnotationUseSiteTarget.SETTER_PARAMETER ||
            it == AnnotationUseSiteTarget.CONSTRUCTOR_PARAMETER
    } ?: false
}

internal fun KtAnnotationEntry.isUseSiteTargetAnnotation(): Boolean {
    return this.useSiteTarget?.getAnnotationUseSiteTarget()?.let {
        it == AnnotationUseSiteTarget.PROPERTY_GETTER ||
            it == AnnotationUseSiteTarget.PROPERTY_SETTER ||
            it == AnnotationUseSiteTarget.SETTER_PARAMETER ||
            it == AnnotationUseSiteTarget.CONSTRUCTOR_PARAMETER ||
            it == AnnotationUseSiteTarget.FIELD
    } ?: false
}

internal fun KaPropertySymbol.toModifiers(): Set<Modifier> {
    val result = mutableSetOf<Modifier>()
    if (visibility != KaSymbolVisibility.PACKAGE_PRIVATE) {
        result.add(visibility.toModifier())
    }
    if (isOverride) {
        result.add(Modifier.OVERRIDE)
    }
    if (isStatic) {
        result.add(Modifier.JAVA_STATIC)
        result.add(Modifier.FINAL)
    }
    // Analysis API returns open for static members which should be ignored.
    if (!isStatic || modality != KaSymbolModality.OPEN) {
        result.add(modality.toModifier())
    }

    if (this is KaKotlinPropertySymbol) {
        if (isLateInit) {
            result.add(Modifier.LATEINIT)
        }
        if (isConst) {
            result.add(Modifier.CONST)
        }
    }
    return result
}
