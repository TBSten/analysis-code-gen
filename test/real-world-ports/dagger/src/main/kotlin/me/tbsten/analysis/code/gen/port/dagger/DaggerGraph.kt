package me.tbsten.analysis.code.gen.port.dagger

import com.squareup.javapoet.ClassName
import com.squareup.javapoet.TypeName

// 参考: google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/binding/{BindingGraphFactory,BindingGraph}.java
//   google/dagger@f7a89b6cea7d47167f2d5f9912f61f3fee333d88:java/dagger/internal/codegen/writing/ComponentRequestRepresentations.java
//   （コンポーネントの束縛グラフと、どの束縛を Provider のフィールド・private メソッドにするか。Native 版は、K（KSP2 + Dagger）の出力と一致した規則だけを書き直した）

/** コンポーネントの中の 1 つの束縛。 */
internal sealed class Binding(
    val type: TypeName,
) {
    val key: String = type.key()

    abstract val scope: ClassName?

    /** この束縛が依存する型（宣言順）。 */
    abstract val dependencies: List<TypeName>

    /** `@BindsInstance`（`create` のパラメータ）。 */
    class Instance(
        val param: Param,
    ) : Binding(param.type) {
        override val scope: ClassName? = null
        override val dependencies: List<TypeName> = emptyList()
    }

    class Inject(
        val injectClass: InjectClass,
    ) : Binding(injectClass.name) {
        override val scope: ClassName? get() = injectClass.scope
        override val dependencies: List<TypeName> get() = injectClass.params.map { it.type }
    }

    class Provides(
        val method: ProvidesMethod,
    ) : Binding(method.returns) {
        override val scope: ClassName? get() = method.scope
        override val dependencies: List<TypeName> get() = method.params.map { it.type }
    }

    /** `@Binds`。コードは持たず、依存先（[BindsMethod.impl]）の別名になる。 */
    class Binds(
        val method: BindsMethod,
    ) : Binding(method.returns) {
        override val scope: ClassName? = null
        override val dependencies: List<TypeName> get() = listOf(method.impl.type)
    }
}

/** Provider のフィールドを持つ束縛。[name] は `<名前>Provider`。 */
internal class FieldBinding(
    val binding: Binding,
    val name: String,
)

/** コンポーネントの private メソッドにする束縛（スコープ無しで、2 か所以上から直接要る）。 */
internal class MethodBinding(
    val binding: Binding,
    val name: String,
)

/** 解決したコンポーネント。[fields]・[methods] は依存を先にした順。 */
internal class ResolvedGraph(
    val fields: List<FieldBinding>,
    val methods: List<MethodBinding>,
    private val bindings: Map<String, Binding>,
) {
    private val fieldByKey = fields.associateBy { it.binding.key }
    private val methodByKey = methods.associateBy { it.binding.key }

    /** [type] を提供する束縛。`@Binds` は依存先まで辿る。 */
    fun target(type: TypeName): Binding {
        var binding = bindings.getValue(type.key())
        while (binding is Binding.Binds) binding = bindings.getValue(binding.dependencies.single().key())
        return binding
    }

    fun isAlias(type: TypeName): Boolean = bindings.getValue(type.key()) is Binding.Binds

    fun fieldOf(binding: Binding): FieldBinding? = fieldByKey[binding.key]

    fun methodOf(binding: Binding): MethodBinding? = methodByKey[binding.key]
}

internal sealed interface GraphResult {
    class Ok(
        val graph: ResolvedGraph,
        val used: List<Binding>,
    ) : GraphResult

    /** 束縛が足りない。後のラウンドで作られるかもしれないので、すぐには error にしない。 */
    class Missing(
        val message: String,
    ) : GraphResult

    class Invalid(
        val message: String,
    ) : GraphResult
}

internal object DaggerGraph {
    fun resolve(
        component: ComponentModel,
        registry: Registry,
    ): GraphResult {
        val bindings = LinkedHashMap<String, Binding>()

        fun add(binding: Binding): GraphResult.Invalid? {
            if (bindings.containsKey(binding.key)) {
                return GraphResult.Invalid("[Dagger/DuplicateBindings] ${binding.type} is bound multiple times")
            }
            bindings[binding.key] = binding
            return null
        }
        for (param in component.creator?.params.orEmpty()) add(Binding.Instance(param))?.let { return it }
        for (module in component.modules) {
            for (method in registry.provides.filter { it.module == module }) add(Binding.Provides(method))?.let { return it }
            for (method in registry.binds.filter { it.module == module }) add(Binding.Binds(method))?.let { return it }
        }

        // 解決した束縛（別名も含む）と、依存を先にした順（別名は含まない）
        val resolved = LinkedHashMap<String, Binding>()
        val order = ArrayList<Binding>()
        val visiting = LinkedHashSet<String>()

        // 鍵に対応する束縛。モジュールに無ければ @Inject constructor のクラス
        fun lookup(type: TypeName): Binding? = bindings[type.key()] ?: registry.injectClasses[type.key()]?.let { Binding.Inject(it) }

        fun visit(type: TypeName): GraphResult? {
            val key = type.key()
            if (key in resolved) return null
            val binding =
                lookup(type)
                    ?: return GraphResult.Missing(
                        "[Dagger/MissingBinding] $type cannot be provided without an @Inject constructor or an @Provides-annotated method.",
                    )
            if (!visiting.add(key)) {
                return GraphResult.Invalid("[Dagger/DependencyCycle] Found a dependency cycle: ${visiting.joinToString(" -> ")} -> $key")
            }
            if (binding.scope != null && binding.scope != component.scope) {
                val scoped = component.scope?.let { "@${it.simpleName()}" } ?: "unscoped"
                return GraphResult.Invalid(
                    "${component.name} ($scoped) may not reference scoped bindings: @${binding.scope!!.simpleName()} ${binding.type}",
                )
            }
            for (dep in binding.dependencies) visit(dep)?.let { return it }
            visiting.remove(key)
            resolved[key] = binding
            bindings.putIfAbsent(key, binding)
            if (binding !is Binding.Binds) order += binding
            return null
        }

        for (entry in component.entryPoints) visit(entry.type)?.let { return it }

        fun target(type: TypeName): Binding {
            var binding = resolved.getValue(type.key())
            while (binding is Binding.Binds) binding = resolved.getValue(binding.dependencies.single().key())
            return binding
        }

        // 依存の無い・スコープの無い束縛は、フィールドもメソッドも持たず、使う所で `new X()`・`Factory.create()` と書く
        fun inlinable(binding: Binding) = binding !is Binding.Instance && binding.scope == null && binding.dependencies.isEmpty()

        // Provider のフィールドを持つ束縛: スコープ付き、または Factory.create に Provider で渡される（フィールドを持つ束縛の依存）
        val fieldKeys = LinkedHashSet<String>()
        var changed = true
        while (changed) {
            changed = false
            for (binding in order) {
                val needs = binding.scope != null || (binding.key in fieldKeys && !inlinable(binding))
                if (needs) {
                    for (dep in binding.dependencies) if (fieldKeys.add(target(dep).key)) changed = true
                    if (fieldKeys.add(binding.key)) changed = true
                }
            }
        }
        // @BindsInstance は、Provider で要るときだけ（直接要る場合は未対応）
        for (binding in order) {
            if (binding is Binding.Instance && binding.key !in fieldKeys) {
                return GraphResult.Invalid("[Native] @BindsInstance ${binding.type} を直接（Provider でなく）受け取る束縛は Native 版が扱えない（ADR-164）")
            }
        }

        // スコープ無しでフィールドを持たない束縛が、2 か所以上から直接要るなら private メソッドにする（上流の `dep()` のようなメソッド）
        val directRequests = HashMap<String, Int>()
        for (entry in component.entryPoints) directRequests.merge(target(entry.type).key, 1, Int::plus)
        for (binding in order) {
            if (binding.key in fieldKeys) continue
            for (dep in binding.dependencies) directRequests.merge(target(dep).key, 1, Int::plus)
        }

        val names = HashSet<String>()

        fun unique(base: String): String {
            var name = base
            var n = 2
            while (!names.add(name)) name = base + n++
            return name
        }
        val fields =
            order.filter { it.key in fieldKeys && !inlinable(it) }.map { FieldBinding(it, unique(baseName(it) + "Provider")) }
        val methods =
            order
                .filter { it.key !in fieldKeys && !inlinable(it) && (directRequests[it.key] ?: 0) >= 2 }
                .map { MethodBinding(it, unique(baseName(it))) }
        return GraphResult.Ok(ResolvedGraph(fields, methods, resolved), order)
    }

    private fun baseName(binding: Binding): String =
        when (binding) {
            is Binding.Instance -> binding.param.name
            is Binding.Provides -> binding.method.name
            is Binding.Inject ->
                binding.injectClass.name
                    .simpleNames()
                    .last()
                    .replaceFirstChar { it.lowercase() }
            is Binding.Binds -> binding.method.name
        }
}
