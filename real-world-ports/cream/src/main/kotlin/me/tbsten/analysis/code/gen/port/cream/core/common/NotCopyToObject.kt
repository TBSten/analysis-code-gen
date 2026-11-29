package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.runtime.CopyToChildren
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument

/**
 * Read the `@CopyToChildren.notCopyToObject` boolean. Returns `null` when the argument is absent (so
 * callers can fall back to the `cream.notCopyToObject` option). KSP2's AA backend omits arguments
 * left at their default from [KSAnnotation.arguments], which is exactly the "unset" case.
 */
internal fun KSAnnotation.notCopyToObject(): Boolean? = getArgument<Boolean>("notCopyToObject")
