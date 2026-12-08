package sample.core

import me.tatarka.inject.annotations.Scope

/** :app の Component が、別モジュールの @Scope として読む。 */
@Scope
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER)
annotation class AppScope
