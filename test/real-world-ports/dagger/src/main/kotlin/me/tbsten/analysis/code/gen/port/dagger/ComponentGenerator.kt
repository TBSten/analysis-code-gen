package me.tbsten.analysis.code.gen.port.dagger

import com.squareup.javapoet.AnnotationSpec
import com.squareup.javapoet.ClassName
import com.squareup.javapoet.CodeBlock
import com.squareup.javapoet.FieldSpec
import com.squareup.javapoet.JavaFile
import com.squareup.javapoet.MethodSpec
import com.squareup.javapoet.ParameterSpec
import com.squareup.javapoet.TypeSpec
import javax.lang.model.element.Modifier

// 参考: google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/writing/{ComponentImplementation,ComponentCreatorImplementationFactory,ComponentRequestRepresentations}.java
//   `Dagger<コンポーネント>` と、その中の Factory（または Builder）・実装クラス。Provider のフィールドを作る順・名前・式の書き方を上流と同じにした

private val PRECONDITIONS = ClassName.get("dagger.internal", "Preconditions")
private val DOUBLE_CHECK = ClassName.get("dagger.internal", "DoubleCheck")
private val INSTANCE_FACTORY = ClassName.get("dagger.internal", "InstanceFactory")

internal object ComponentGenerator {
    fun generate(
        component: ComponentModel,
        graph: ResolvedGraph,
    ): GeneratedJava {
        val creator = component.creator
        val creatorParams = creator?.params.orEmpty()
        val daggerName = daggerName(component.name)
        val implName = component.name.simpleNames().last() + "Impl"
        val implField =
            component.name
                .simpleNames()
                .last()
                .replaceFirstChar { it.lowercase() } + "Impl"

        val root =
            TypeSpec
                .classBuilder(daggerName)
                .addAnnotations(generatedAnnotations())
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build())
        val newImpl = CodeBlock.of("new \$L(\$L)", implName, creatorParams.joinToString(", ") { it.name })
        if (creator != null) {
            // @Component.Factory: factory() が Factory を返す。create の引数が無いときは Dagger<コンポーネント>.create() も作る
            root.addMethod(creatorEntry("factory", creator.name, CodeBlock.of("new \$L()", "Factory")))
            if (creatorParams.isEmpty()) {
                root.addMethod(creatorEntry("create", component.name, CodeBlock.of("new \$L().\$L()", "Factory", creator.methodName)))
            }
            root.addType(
                TypeSpec
                    .classBuilder("Factory")
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                    .addSuperinterface(creator.name)
                    .addMethod(
                        MethodSpec
                            .methodBuilder(creator.methodName)
                            .addAnnotation(Override::class.java)
                            .addModifiers(Modifier.PUBLIC)
                            .returns(component.name)
                            .apply { creatorParams.forEach { addParameter(it.type, it.name) } }
                            .apply { creatorParams.forEach { addStatement("\$T.checkNotNull(\$N)", PRECONDITIONS, it.name) } }
                            .addStatement("return \$L", newImpl)
                            .build(),
                    ).build(),
            )
        } else {
            // 生成のしかたを書いていないコンポーネント: builder()・create() と、public な Builder
            val builder = ClassName.get("", "Builder")
            root.addMethod(creatorEntry("builder", builder, CodeBlock.of("new \$T()", builder)))
            root.addMethod(creatorEntry("create", component.name, CodeBlock.of("new \$T().build()", builder)))
            root.addType(
                TypeSpec
                    .classBuilder("Builder")
                    .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                    .addMethod(MethodSpec.constructorBuilder().addModifiers(Modifier.PRIVATE).build())
                    .addMethod(
                        MethodSpec
                            .methodBuilder("build")
                            .addModifiers(Modifier.PUBLIC)
                            .returns(component.name)
                            .addStatement("return \$L", newImpl)
                            .build(),
                    ).build(),
            )
        }

        val impl =
            TypeSpec
                .classBuilder(implName)
                .addModifiers(Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .addSuperinterface(component.name)
                .addField(
                    FieldSpec
                        .builder(ClassName.get("", implName), implField, Modifier.PRIVATE, Modifier.FINAL)
                        .initializer("this")
                        .build(),
                )
        for (field in graph.fields) impl.addField(FieldSpec.builder(providerOf(field.binding.type), field.name).build())
        val paramNames = creatorParams.associate { it.name to it.name + "Param" }
        impl.addMethod(
            MethodSpec
                .constructorBuilder()
                .apply { creatorParams.forEach { addParameter(it.type.box(), paramNames.getValue(it.name)) } }
                // 上流は、コンストラクタの本体を「空行・initialize の呼び出し・空行」にする
                .addCode("\n")
                .addStatement("initialize(\$L)", creatorParams.joinToString(", ") { paramNames.getValue(it.name) })
                .addCode("\n")
                .build(),
        )
        for (method in graph.methods) {
            impl.addMethod(
                MethodSpec
                    .methodBuilder(method.name)
                    .returns(method.binding.type)
                    .addStatement("return \$L", creation(method.binding, graph))
                    .build(),
            )
        }
        impl.addMethod(initialize(creatorParams, graph, paramNames))
        for (entry in component.entryPoints) {
            impl.addMethod(
                MethodSpec
                    .methodBuilder(entry.javaName)
                    .addAnnotation(Override::class.java)
                    .addModifiers(Modifier.PUBLIC)
                    .returns(entry.type)
                    .addStatement("return \$L", instanceExpression(graph.target(entry.type), graph))
                    .build(),
            )
        }
        root.addType(impl.build())
        return JavaFile
            .builder(daggerName.packageName(), root.build())
            .skipJavaLangImports(true)
            .build()
            .toGenerated()
    }

    private fun creatorEntry(
        name: String,
        returns: com.squareup.javapoet.TypeName,
        value: CodeBlock,
    ): MethodSpec =
        MethodSpec
            .methodBuilder(name)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
            .returns(returns)
            .addStatement("return \$L", value)
            .build()

    private fun initialize(
        creatorParams: List<Param>,
        graph: ResolvedGraph,
        paramNames: Map<String, String>,
    ): MethodSpec {
        val method =
            MethodSpec
                .methodBuilder("initialize")
                .addAnnotation(AnnotationSpec.builder(SuppressWarnings::class.java).addMember("value", "\$S", "unchecked").build())
                .addModifiers(Modifier.PRIVATE)
                .apply {
                    creatorParams.forEach {
                        addParameter(
                            ParameterSpec.builder(it.type.box(), paramNames.getValue(it.name), Modifier.FINAL).build(),
                        )
                    }
                }
        for (field in graph.fields) {
            val binding = field.binding
            val creation: CodeBlock =
                when (binding) {
                    is Binding.Instance -> CodeBlock.of("\$T.create(\$L)", INSTANCE_FACTORY, paramNames.getValue(binding.param.name))
                    else -> factoryCreate(binding, graph)
                }
            val scoped = if (binding.scope != null) CodeBlock.of("\$T.provider(\$L)", DOUBLE_CHECK, creation) else creation
            method.addStatement("this.\$N = \$L", field.name, scoped)
        }
        return method.build()
    }

    /** 束縛の Factory を作る式（`X_Factory.create(<依存の Provider>)`）。 */
    private fun factoryCreate(
        binding: Binding,
        graph: ResolvedGraph,
    ): CodeBlock {
        val factory =
            when (binding) {
                is Binding.Inject -> FactoryGenerator.factoryName(binding.injectClass.name)
                is Binding.Provides -> FactoryGenerator.providesFactoryName(binding.method)
                else -> error("Factory を持たない束縛: ${binding.type}")
            }
        val args = CodeBlock.join(binding.dependencies.map { providerExpression(it, graph) }, ", ")
        return CodeBlock.of("\$T.create(\$L)", factory, args)
    }

    /** 依存の Provider の式。フィールドがあればその名前、無ければ（依存の無い束縛）`Factory.create()`。`@Binds` の別名は raw の Provider にキャストする。 */
    private fun providerExpression(
        type: com.squareup.javapoet.TypeName,
        graph: ResolvedGraph,
    ): CodeBlock {
        val binding = graph.target(type)
        val inner = graph.fieldOf(binding)?.let { CodeBlock.of("\$N", it.name) } ?: factoryCreate(binding, graph)
        return if (graph.isAlias(type)) CodeBlock.of("((\$T) (\$L))", DAGGER_PROVIDER, inner) else inner
    }

    /** 束縛のインスタンスを得る式。フィールドがあれば `get()`、メソッドがあればその呼び出し、どちらも無ければその場で作る。 */
    private fun instanceExpression(
        binding: Binding,
        graph: ResolvedGraph,
    ): CodeBlock {
        graph.fieldOf(binding)?.let { return CodeBlock.of("\$N.get()", it.name) }
        graph.methodOf(binding)?.let { return CodeBlock.of("\$N()", it.name) }
        return creation(binding, graph)
    }

    /** 束縛のインスタンスをその場で作る式。 */
    private fun creation(
        binding: Binding,
        graph: ResolvedGraph,
    ): CodeBlock {
        val args = CodeBlock.join(binding.dependencies.map { instanceExpression(graph.target(it), graph) }, ", ")
        return when (binding) {
            is Binding.Inject -> CodeBlock.of("new \$T(\$L)", binding.injectClass.name, args)
            is Binding.Provides ->
                CodeBlock.of("\$T.\$L(\$L)", FactoryGenerator.providesFactoryName(binding.method), binding.method.name, args)
            else -> error("その場で作れない束縛: ${binding.type}")
        }
    }

    fun daggerName(component: ClassName): ClassName =
        ClassName.get(component.packageName(), "Dagger" + component.simpleNames().joinToString("_"))
}
