/*
 * Copyright cream.kt contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * （上流のファイルにヘッダが無いため、TBSten/cream の LICENSE に基づき追記）
 */
// Ported-From: TBSten/cream@2162ec8d5261e3cb047de6825545f589102caab5:cream-ksp/src/main/kotlin/me/tbsten/cream/ksp/core/sealedCopy/SealedCopy.kt
// Modified-By: analysis-code-gen contributors, 2026
// Modifications: パッケージ名と import を変更（KSP の型は ks/、cream-runtime の注釈・定数は runtime/ の同名のものに）。KDoc のリンクのパッケージ名を追従。 注釈の指定を `X::class` から runtime/ の名前（`X`）に変更。
package me.tbsten.analysis.code.gen.port.cream.core.sealedCopy

import me.tbsten.analysis.code.gen.port.cream.ks.KSPLogger
import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.KSPropertyDeclaration
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyVisibility
import me.tbsten.analysis.code.gen.port.cream.runtime.NonCopyableStrategy
import me.tbsten.analysis.code.gen.port.cream.runtime.SealedCopy
import me.tbsten.analysis.code.gen.port.cream.core.common.SealedCopySourceAnnotation
import me.tbsten.analysis.code.gen.port.cream.core.common.annotationsOf
import me.tbsten.analysis.code.gen.port.cream.core.common.renderSealedReceiverType
import me.tbsten.analysis.code.gen.port.cream.core.common.renderTypeParameterList
import me.tbsten.analysis.code.gen.port.cream.core.common.renderWhenBranchType
import me.tbsten.analysis.code.gen.port.cream.core.common.renderWhereClause
import me.tbsten.analysis.code.gen.port.cream.core.common.toModifierString
import me.tbsten.analysis.code.gen.port.cream.options.CreamOptions
import me.tbsten.analysis.code.gen.port.cream.util.ksp.asString
import me.tbsten.analysis.code.gen.port.cream.util.ksp.collectConcreteSubclasses

/**
 * Append a single `<sealedType>.<funName>(...)` extension that returns the sealed parent
 * type itself (or its nullable form), dispatching to each leaf subclass's `copy(...)`.
 *
 * Behaviour follows the contract documented on [me.tbsten.cream.SealedCopy]. The leaf analysis
 * lives in [SealedCopyLeaf.kt][classify], type-text rendering in
 * core/common's [SealedTypeRendering.kt][renderSealedReceiverType], KDoc in [appendSealedCopyKDoc] and the
 * non-copyable diagnostic in [nonCopyableErrorException].
 *
 * Callers must validate every subtype's `@SealedCopy.Via` delegate with [collectSealedCopyViaErrors]
 * (and generate nothing on errors) **before** calling — once per sealed class, not per annotation:
 * `@SealedCopy` is `@Repeatable` and this function runs once per occurrence, so validating here would
 * report the same errors once per stacked annotation. A signature-mismatched delegate would otherwise
 * generate a call that infinitely recurses (StackOverflowError) or fails at the user's compiler.
 */
context(options: CreamOptions, logger: KSPLogger)
internal fun Appendable.appendSealedCopyFunction(
    sealedClass: KSClassDeclaration,
    funName: String,
    nonCopyableStrategy: NonCopyableStrategy,
    omitPackages: List<String>,
    generateSourceAnnotation: SealedCopySourceAnnotation,
) {
    val abstractProperties = sealedClass.collectAbstractProperties()

    val classifiedLeaves =
        sealedClass
            .collectConcreteSubclasses()
            .map { it.classify(abstractProperties) }
            .toList()
    val nonCopyableLeaves = classifiedLeaves.filterIsInstance<SealedCopyLeaf.NonCopyable>()

    if (nonCopyableStrategy == NonCopyableStrategy.ERROR && nonCopyableLeaves.isNotEmpty()) {
        val exception = nonCopyableErrorException(sealedClass, nonCopyableLeaves, funName)
        // Report a clean positioned COMPILATION_ERROR and emit nothing for this function so the
        // transactional output buffer leaves no partial file behind.
        logger.error(exception.message.orEmpty(), sealedClass)
        return
    }

    val nullable = nonCopyableStrategy == NonCopyableStrategy.RETURN_NULL && nonCopyableLeaves.isNotEmpty()
    val returnTypeText = renderSealedReceiverType(sealedClass, omitPackages) + if (nullable) "?" else ""

    // A param is REQUIRED when it does NOT receive a `= this.x` default in the emitted header,
    // i.e. the abstract property is marked @SealedCopy.Exclude.
    val requiredParamNames =
        abstractProperties
            .filter { it.annotationsOf(SealedCopy.Exclude).any() }
            .map { it.simpleName.asString() }

    appendSealedCopyKDoc(sealedClass, funName, classifiedLeaves, nullable, generateSourceAnnotation, requiredParamNames)
    appendSealedCopyHeader(sealedClass, funName, returnTypeText, abstractProperties, omitPackages, generateSourceAnnotation.visibility)
    appendSealedCopyBody(sealedClass, classifiedLeaves, nonCopyableStrategy)
}

context(options: CreamOptions)
private fun Appendable.appendSealedCopyHeader(
    sealedClass: KSClassDeclaration,
    funName: String,
    returnTypeText: String,
    abstractProperties: List<KSPropertyDeclaration>,
    omitPackages: List<String>,
    visibility: CopyVisibility,
) {
    append(visibility.toModifierString(sealedClass))
    append(" fun ")
    append(renderTypeParameterList(sealedClass.typeParameters, omitPackages))
    if (sealedClass.typeParameters.isNotEmpty()) append(" ")
    append(renderSealedReceiverType(sealedClass, omitPackages))
    append(".")
    append(funName)
    append("(")
    appendLine()
    abstractProperties.forEach { prop ->
        val typeText = prop.type.resolve().asString(omitPackages = omitPackages)
        val propName = prop.simpleName.asString()
        val excluded = prop.annotationsOf(SealedCopy.Exclude).any()
        if (excluded) {
            appendLine("    $propName: $typeText,")
        } else {
            appendLine("    $propName: $typeText = this.$propName,")
        }
    }
    append("): ")
    append(returnTypeText)
    append(renderWhereClause(sealedClass.typeParameters, omitPackages))
    append(" = when (this) {")
    appendLine()
}

private fun Appendable.appendSealedCopyBody(
    sealedClass: KSClassDeclaration,
    classifiedLeaves: List<SealedCopyLeaf>,
    nonCopyableStrategy: NonCopyableStrategy,
) {
    classifiedLeaves.forEach { leaf ->
        when (leaf) {
            is SealedCopyLeaf.Copyable -> {
                // Build the call from the delegate's own parameters (`parameterName = abstractProperty`) rather
                // than from all abstract properties, so a @Via delegate with renamed / subset parameters resolves
                // to the member function and never falls back to this generated extension (infinite recursion).
                val args =
                    leaf.argumentBindings.joinToString(", ") { binding ->
                        "${binding.parameterName} = ${binding.abstractPropertyName}"
                    }
                appendLine("    is ${renderWhenBranchType(leaf.declaration, sealedClass)} -> this.${leaf.funName}($args)")
            }

            is SealedCopyLeaf.NonCopyable -> {
                val whenBranchValue =
                    when (nonCopyableStrategy) {
                        NonCopyableStrategy.RETURN_AS_IS -> "this"
                        NonCopyableStrategy.RETURN_NULL -> "null"
                        // ERROR has already been handled above; emit RETURN_AS_IS as a defensive default.
                        NonCopyableStrategy.ERROR -> "this"
                    }
                appendLine("    is ${renderWhenBranchType(leaf.declaration, sealedClass)} -> $whenBranchValue")
            }
        }
    }
    appendLine("}")
    appendLine()
}
