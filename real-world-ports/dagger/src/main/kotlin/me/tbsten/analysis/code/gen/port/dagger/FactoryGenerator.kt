package me.tbsten.analysis.code.gen.port.dagger

import com.squareup.javapoet.AnnotationSpec
import com.squareup.javapoet.ClassName
import com.squareup.javapoet.CodeBlock
import com.squareup.javapoet.FieldSpec
import com.squareup.javapoet.JavaFile
import com.squareup.javapoet.MethodSpec
import com.squareup.javapoet.ParameterizedTypeName
import com.squareup.javapoet.TypeName
import com.squareup.javapoet.TypeSpec
import javax.lang.model.element.Modifier

// 参考: google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/writing/{FactoryGenerator,InjectionOrProvisionProviderCreator}.java
//   `@Inject` コンストラクタ・`@Provides` メソッドごとに作る `<名前>_Factory`・`<モジュール>_<メソッド>Factory`。
//   JavaPoet で、クラスの注釈・メソッドの並び・名前を上流と同じにした（K と生成物が一致する）

internal val DAGGER_PROVIDER: ClassName = ClassName.get("dagger.internal", "Provider")
private val FACTORY = ClassName.get("dagger.internal", "Factory")
private val PRECONDITIONS = ClassName.get("dagger.internal", "Preconditions")
private val SCOPE_METADATA = ClassName.get("dagger.internal", "ScopeMetadata")
private val QUALIFIER_METADATA = ClassName.get("dagger.internal", "QualifierMetadata")
private val DAGGER_GENERATED = ClassName.get("dagger.internal", "DaggerGenerated")
private val GENERATED = ClassName.get("javax.annotation.processing", "Generated")

internal fun providerOf(type: TypeName): TypeName = ParameterizedTypeName.get(DAGGER_PROVIDER, type.box())

/** `@Generated`・`@SuppressWarnings`（上流の `GeneratedAnnotations` と `SourceFiles` の定数）。 */
internal fun generatedAnnotations(): List<AnnotationSpec> =
    listOf(
        AnnotationSpec.builder(DAGGER_GENERATED).build(),
        AnnotationSpec
            .builder(GENERATED)
            .addMember("value", "\$S", "dagger.internal.codegen.ComponentProcessor")
            .addMember("comments", "\$S", "https://dagger.dev")
            .build(),
        AnnotationSpec
            .builder(SuppressWarnings::class.java)
            .apply {
                listOf(
                    "unchecked",
                    "rawtypes",
                    "KotlinInternal",
                    "KotlinInternalInJava",
                    "cast",
                    "deprecation",
                    "nullness:initialization.field.uninitialized",
                ).forEach { addMember("value", "\$S", it) }
            }.build(),
    )

internal class GeneratedJava(
    val packageName: String,
    val name: String,
    val content: String,
)

internal fun JavaFile.toGenerated(): GeneratedJava = GeneratedJava(packageName, typeSpec.name, toString())

internal object FactoryGenerator {
    fun forInject(inject: InjectClass): GeneratedJava {
        val name = factoryName(inject.name)
        val type = inject.name
        val create =
            body(
                factory = name,
                produces = type,
                params = inject.params,
                scope = inject.scope,
                getCall = { args -> "newInstance($args)" },
                staticMethod =
                    MethodSpec
                        .methodBuilder("newInstance")
                        .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                        .returns(type)
                        .apply { inject.params.forEach { addParameter(it.type, it.name) } }
                        .addStatement("return new \$T(\$L)", type, inject.params.joinToString(", ") { it.name })
                        .build(),
            )
        return JavaFile
            .builder(name.packageName(), create)
            .skipJavaLangImports(true)
            .build()
            .toGenerated()
    }

    fun forProvides(method: ProvidesMethod): GeneratedJava {
        val name = providesFactoryName(method)
        val callTarget = if (method.moduleIsObject) CodeBlock.of("\$T.INSTANCE", method.module) else error("instance module")
        val call = CodeBlock.of("\$L.\$L(\$L)", callTarget, method.name, method.params.joinToString(", ") { it.name })
        val staticMethod =
            MethodSpec
                .methodBuilder(method.name)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .returns(method.returns)
                .apply { method.params.forEach { addParameter(it.type, it.name) } }
                .addStatement(
                    "return \$L",
                    if (method.returns.isPrimitive) call else CodeBlock.of("\$T.checkNotNullFromProvides(\$L)", PRECONDITIONS, call),
                ).build()
        val spec =
            body(
                factory = name,
                produces = method.returns,
                params = method.params,
                scope = method.scope,
                getCall = { args -> "${method.name}($args)" },
                staticMethod = staticMethod,
            )
        return JavaFile
            .builder(name.packageName(), spec)
            .skipJavaLangImports(true)
            .build()
            .toGenerated()
    }

    private fun body(
        factory: ClassName,
        produces: TypeName,
        params: List<Param>,
        scope: ClassName?,
        getCall: (String) -> String,
        staticMethod: MethodSpec,
    ): TypeSpec {
        val builder =
            TypeSpec
                .classBuilder(factory)
                .addAnnotation(
                    AnnotationSpec
                        .builder(SCOPE_METADATA)
                        .apply { scope?.let { addMember("value", "\$S", it.canonicalName()) } }
                        .build(),
                ).addAnnotation(AnnotationSpec.builder(QUALIFIER_METADATA).build())
                .addAnnotations(generatedAnnotations())
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addSuperinterface(ParameterizedTypeName.get(FACTORY, produces.box()))
        val providerFields = params.map { it to "${it.name}Provider" }
        for ((param, field) in providerFields) {
            builder.addField(FieldSpec.builder(providerOf(param.type), field, Modifier.PRIVATE, Modifier.FINAL).build())
        }
        // 依存が無い Factory は、インスタンスを 1 つだけ持つ（コンストラクタを持たず、create は InstanceHolder を返す）
        if (providerFields.isNotEmpty()) {
            builder.addMethod(
                MethodSpec
                    .constructorBuilder()
                    .addModifiers(Modifier.PRIVATE)
                    .apply { providerFields.forEach { (param, field) -> addParameter(providerOf(param.type), field) } }
                    .apply { providerFields.forEach { (_, field) -> addStatement("this.\$N = \$N", field, field) } }
                    .build(),
            )
        }
        builder.addMethod(
            MethodSpec
                .methodBuilder("get")
                .addAnnotation(Override::class.java)
                .addModifiers(Modifier.PUBLIC)
                .returns(produces.box())
                .addStatement("return \$L", getCall(providerFields.joinToString(", ") { (_, field) -> "$field.get()" }))
                .build(),
        )
        builder.addMethod(
            MethodSpec
                .methodBuilder("create")
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .returns(factory)
                .apply { providerFields.forEach { (param, field) -> addParameter(providerOf(param.type), field) } }
                .apply {
                    if (providerFields.isEmpty()) {
                        addStatement("return \$N.INSTANCE", "InstanceHolder")
                    } else {
                        addStatement("return new \$T(\$L)", factory, providerFields.joinToString(", ") { it.second })
                    }
                }.build(),
        )
        builder.addMethod(staticMethod)
        if (providerFields.isEmpty()) {
            builder.addType(
                TypeSpec
                    .classBuilder("InstanceHolder")
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                    .addField(
                        FieldSpec
                            .builder(factory, "INSTANCE", Modifier.STATIC, Modifier.FINAL)
                            .initializer("new \$T()", factory)
                            .build(),
                    ).build(),
            )
        }
        return builder.build()
    }

    fun factoryName(type: ClassName): ClassName = ClassName.get(type.packageName(), type.simpleNames().joinToString("_") + "_Factory")

    fun providesFactoryName(method: ProvidesMethod): ClassName =
        ClassName.get(
            method.module.packageName(),
            method.module.simpleNames().joinToString("_") + "_" + method.name.replaceFirstChar { it.uppercase() } + "Factory",
        )
}
