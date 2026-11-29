package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSName

internal fun omitPackagesFor(basePackage: KSName): List<String> = listOf("kotlin", basePackage.asString())
