package me.tbsten.analysis.code.gen.port.cream.util.ksp

import me.tbsten.analysis.code.gen.port.cream.ks.KSType
import me.tbsten.analysis.code.gen.port.cream.ks.KSTypeParameter
import me.tbsten.analysis.code.gen.port.cream.ks.Variance

internal fun KSType.asString(
    omitPackages: List<String> = listOf("kotlin"),
    typeParameterToString: (KSType) -> String = { it.declaration.simpleName.asString() },
): String =
    buildString {
        val type = this@asString
        append(
            when (type.declaration) {
                is KSTypeParameter -> typeParameterToString(type)
                else ->
                    type.declaration
                        .let {
                            // remove package in omitPackages
                            if (it.packageName.asString() in omitPackages) {
                                it.qualifiedName!!
                                    .asString()
                                    .removePrefix("${it.packageName.asString()}.")
                            } else {
                                it.qualifiedName!!.asString()
                            }
                        }
            },
        )

        // type parameters
        if (arguments.isNotEmpty()) {
            append("<")

            append(
                arguments.joinToString(", ") { typeArg ->
                    // type variance
                    when (typeArg.variance) {
                        Variance.STAR -> "*"
                        Variance.INVARIANT,
                        Variance.COVARIANT,
                        Variance.CONTRAVARIANT,
                        -> {
                            if (typeArg.variance != Variance.INVARIANT) {
                                append(typeArg.variance.label)
                                append(" ")
                            }
                            typeArg.type!!.resolve().asString(
                                omitPackages = omitPackages,
                                typeParameterToString = typeParameterToString,
                            )
                        }
                    }
                },
            )
            append(">")
        }

        if (isMarkedNullable) append("?")
    }
