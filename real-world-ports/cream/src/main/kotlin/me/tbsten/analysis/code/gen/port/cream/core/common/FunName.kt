package me.tbsten.analysis.code.gen.port.cream.core.common

import me.tbsten.analysis.code.gen.port.cream.ks.KSAnnotation
import me.tbsten.analysis.code.gen.port.cream.runtime.DefaultCopyFunctionName
import me.tbsten.analysis.code.gen.port.cream.util.ksp.getArgument

/**
 * Read a `funName` template from an annotation argument. KSP surfaces the (constant-folded)
 * string the user wrote, e.g. `"to" + CopyTargetSimpleName` becomes
 * `"to{{cream:CopyTargetSimpleName}}"`. Falls back to [DefaultCopyFunctionName] when the
 * argument is absent, so omitting `funName` keeps cream's derived name.
 */
internal fun KSAnnotation.funNameTemplate(name: String = "funName"): String = getArgument<String>(name) ?: DefaultCopyFunctionName
