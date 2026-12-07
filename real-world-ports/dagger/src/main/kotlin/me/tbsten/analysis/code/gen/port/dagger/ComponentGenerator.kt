package me.tbsten.analysis.code.gen.port.dagger

import com.squareup.javapoet.AnnotationSpec
import com.squareup.javapoet.ClassName
import com.squareup.javapoet.CodeBlock
import com.squareup.javapoet.FieldSpec
import com.squareup.javapoet.JavaFile
import com.squareup.javapoet.MethodSpec
import com.squareup.javapoet.ParameterSpec
import com.squareup.javapoet.TypeName
import com.squareup.javapoet.TypeSpec
import javax.lang.model.element.Modifier

// 参考: google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/writing/{ComponentImplementation,ComponentCreatorImplementationFactory,ComponentRequestRepresentations}.java
//   `Dagger<コンポーネント>` と、その中の Factory・実装クラス。Provider のフィールドを作る順・名前・式の書き方を上流と同じにした

private val PRECONDITIONS = ClassName.get("dagger.internal", "Preconditions")
private val DOUBLE_CHECK = ClassName.get("dagger.internal", "DoubleCheck")
private val INSTANCE_FACTORY = ClassName.get("dagger.internal", "InstanceFactory")

internal object ComponentGenerator {
    fun generate(
        component: ComponentModel,
        graph: ResolvedGraph,
    ): GeneratedJava {
        val creator = component.creator ?: error("creator は呼び出し側で確かめる")
        val daggerName = daggerName(component.name)
        val impl = ClassName.get("", component.name.simpleNames().last() + "Impl")
        val implField = implFieldName(component.name)

        val root =
            TypeSpec
                .classBuilder(daggerName)
                .addAnnotations(generatedAnnotations())
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build())
                .addMethod(
                    MethodSpec
                        .methodBuilder("factory")
                        .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                        .returns(creator.name)
                        .addStatement("return new \$L()", "Factory")
                        .build(),
                )

        // Factory: create(@BindsInstance …) が、実装クラスを作る
        val create =
            MethodSpec
                .methodBuilder(creator.methodName)
                .addAnnotation(Override::class.java)
                .addModifiers(Modifier.PUBLIC)
                .returns(component.name)
                .apply { creator.params.forEach { addParameter(it.type, it.name) } }
                .apply { creator.params.filter { !it.type.isPrimitive || true }.forEach { addStatement("\$T.checkNotNull(\$N)", PRECONDITIONS, it.name) } }
                .addStatement("return new \$L(\$L)", impl.simpleName(), creator.params.joinToString(", ") { it.name })
                .build()
        root.addType(
            TypeSpec
                .classBuilder("Factory")
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .addSuperinterface(creator.name)
                .addMethod(create)
                .build(),
        )

        val implSpec =
            TypeSpec
                .classBuilder(impl.simpleName())
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .addSuperinterface(component.name)
                .addField(
                    FieldSpec
                        .builder(ClassName.get("", impl.simpleName()), implField, Modifier.PRIVATE, Modifier.FINAL)
                        .initializer("this")
                        .build(),
                )
        for (field in graph.fields) {
            implSpec.addField(FieldSpec.builder(providerOf(field.binding.type), field.fieldName).build())
        }
        val paramNames = creator.params.associate { it.name to it.name + "Param" }
        implSpec.addMethod(
            MethodSpec
                .constructorBuilder()
                .apply { creator.params.forEach { addParameter(it.type.box(), paramNames.getValue(it.name)) } }
                // 上流は、コンストラクタの本体を「空行・initialize の呼び出し・空行」にする
                .addCode("\n")
                .addStatement("initialize(\$L)", creator.params.joinToString(", ") { paramNames.getValue(it.name) })
                .addCode("\n")
                .build(),
        )
        implSpec.addMethod(initialize(creator, graph, paramNames))
        for (entry in component.entryPoints) {
            val binding = graph.bindings.getValue(entry.type.key())
            implSpec.addMethod(
                MethodSpec
                    .methodBuilder(entry.javaName)
                    .addAnnotation(Override::class.java)
                    .addModifiers(Modifier.PUBLIC)
                    .returns(entry.type)
                    .addStatement("return \$L", instanceExpression(binding, graph))
                    .build(),
            )
        }
        root.addType(implSpec.build())
        return JavaFile.builder(daggerName.packageName(), root.build()).skipJavaLangImports(true).build().toGenerated()
    }

    private fun initialize(
        creator: Creator,
        graph: ResolvedGraph,
        paramNames: Map<String, String>,
    ): MethodSpec {
        val method =
            MethodSpec
                .methodBuilder("initialize")
                .addAnnotation(AnnotationSpec.builder(SuppressWarnings::class.java).addMember("value", "\$S", "unchecked").build())
                .addModifiers(Modifier.PRIVATE)
                .apply {
                    creator.params.forEach { addParameter(ParameterSpec.builder(it.type.box(), paramNames.getValue(it.name), Modifier.FINAL).build()) }
                }
        for (field in graph.fields) {
            val binding = field.binding
            val creation: CodeBlock =
                when (binding) {
                    is Binding.Instance -> CodeBlock.of("\$T.create(\$L)", INSTANCE_FACTORY, paramNames.getValue(binding.param.name))
                    is Binding.Inject ->
                        CodeBlock.of(
                            "\$T.create(\$L)",
                            FactoryGenerator.factoryName(binding.injectClass.name),
                            providerArgs(binding.dependencies, graph),
                        )
                    is Binding.Provides ->
                        CodeBlock.of(
                            "\$T.create(\$L)",
                            FactoryGenerator.providesFactoryName(binding.method),
                            providerArgs(binding.dependencies, graph),
                        )
                }
            val scoped = if (binding.scope != null) CodeBlock.of("\$T.provider(\$L)", DOUBLE_CHECK, creation) else creation
            method.addStatement("this.\$N = \$L", field.fieldName, scoped)
        }
        return method.build()
    }

    private fun providerArgs(
        dependencies: List<TypeName>,
        graph: ResolvedGraph,
    ): CodeBlock =
        dependencies
            .map { CodeBlock.of("\$N", graph.fieldOf(graph.bindings.getValue(it.key()))!!.fieldName) }
            .let { CodeBlock.join(it, ", ") }

    /** 束縛のインスタンスを得る式。Provider のフィールドがあればそれの `get()`、無ければ（スコープ無し）その場で作る。 */
    private fun instanceExpression(
        binding: Binding,
        graph: ResolvedGraph,
    ): CodeBlock {
        graph.fieldOf(binding)?.let { return CodeBlock.of("\$N.get()", it.fieldName) }
        val args =
            CodeBlock.join(binding.dependencies.map { instanceExpression(graph.bindings.getValue(it.key()), graph) }, ", ")
        return when (binding) {
            is Binding.Inject -> CodeBlock.of("new \$T(\$L)", binding.injectClass.name, args)
            is Binding.Provides ->
                CodeBlock.of("\$T.\$L(\$L)", FactoryGenerator.providesFactoryName(binding.method), binding.method.name, args)
            is Binding.Instance -> error("Instance は Provider のフィールドを持つ")
        }
    }

    fun daggerName(component: ClassName): ClassName =
        ClassName.get(component.packageName(), "Dagger" + component.simpleNames().joinToString("_"))

    private fun implFieldName(component: ClassName): String =
        component.simpleNames().last().replaceFirstChar { it.lowercase() } + "Impl"
}
