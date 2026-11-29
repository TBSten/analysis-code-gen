package me.tbsten.analysis.code.gen.port.cream.util.ksp

import me.tbsten.analysis.code.gen.port.cream.ks.KSClassDeclaration
import me.tbsten.analysis.code.gen.port.cream.ks.Modifier

internal fun KSClassDeclaration.isSealed(): Boolean = modifiers.contains(Modifier.SEALED)
