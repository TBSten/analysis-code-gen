package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSDeclaration
import me.tbsten.analysis.code.gen.port.cream.core.error.UnknownCreamException
import me.tbsten.analysis.code.gen.port.cream.runtime.CreamAnnotation

internal val KSDeclaration.fullName: String
    get() =
        qualifiedName?.asString()
            ?: throw UnknownCreamException("qualifiedName is null")

internal val KSDeclaration.underPackageName: String
    get() = fullName.replace("${packageName.asString()}.", "")

internal val CreamAnnotation.fullName: String
    get() =
        qualifiedName
            ?: throw UnknownCreamException("qualifiedName is null")
