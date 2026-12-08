package me.tbsten.analysis.code.gen.port.cream.ks

// KSP の `KSNode.validate()`（KSValidateVisitor）と同じ範囲を見る。エラー型が 1 つでもあれば false。
// 参考: google/ksp の KSValidateVisitor（名前と見る範囲だけを参考にし、コードは写していない）

internal fun KSAnnotated.validate(): Boolean =
    when (this) {
        is KSClassDeclaration -> validateClass(this)
        is KSFunctionDeclaration -> validateFunction(this)
        is KSPropertyDeclaration -> validateProperty(this)
        is KSValueParameter -> validateReference(type) && annotationsValid(this)
        is KSDeclaration -> validateDeclaration(this)
        else -> annotationsValid(this)
    }

private fun validateType(type: KSType): Boolean = !type.isError && type.arguments.all { it.type?.let(::validateReference) != false }

private fun validateReference(reference: KSTypeReference): Boolean = validateType(reference.resolve())

private fun annotationsValid(annotated: KSAnnotated): Boolean = annotated.annotations.all(::validateAnnotation)

private fun validateAnnotation(annotation: KSAnnotation): Boolean {
    if (!validateReference(annotation.annotationType)) return false

    fun valid(value: Any?): Boolean =
        when (value) {
            is KSType -> validateType(value)
            is KSAnnotation -> validateAnnotation(value)
            is List<*> -> value.all(::valid)
            else -> true
        }
    return annotation.arguments.all { valid(it.value) }
}

private fun validateTypeParameter(parameter: KSTypeParameter): Boolean = parameter.bounds.all(::validateReference)

private fun validateDeclaration(declaration: KSDeclaration): Boolean =
    declaration.typeParameters.all(::validateTypeParameter) && annotationsValid(declaration)

private fun validateClass(declaration: KSClassDeclaration): Boolean =
    !declaration.asStarProjectedType().isError &&
        declaration.superTypes.all(::validateReference) &&
        validateDeclaration(declaration) &&
        declaration.declarations.all { it.validate() }

private fun validateFunction(function: KSFunctionDeclaration): Boolean =
    (function.returnType?.let(::validateReference) != false) &&
        function.parameters.all { it.validate() } &&
        validateDeclaration(function)

private fun validateProperty(property: KSPropertyDeclaration): Boolean = validateReference(property.type) && validateDeclaration(property)
