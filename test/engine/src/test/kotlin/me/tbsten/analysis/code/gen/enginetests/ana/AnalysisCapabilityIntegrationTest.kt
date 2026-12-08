package me.tbsten.analysis.code.gen.enginetests.ana

import io.kotest.matchers.shouldBe
import me.tbsten.analysis.code.gen.enginetests.support.processorProvider
import me.tbsten.analysis.code.gen.enginetests.support.runNative
import me.tbsten.analysis.code.gen.processor.AnalysisCodegenRoundContext
import me.tbsten.analysis.code.gen.testfoundation.IntegrationSpec
import me.tbsten.analysis.code.gen.testfoundation.Milestone
import me.tbsten.analysis.code.gen.testfoundation.PendingCase
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.KaClassKind
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolModality
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaStarTypeProjection
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeArgumentWithVariance
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

private val M1 = PendingCase(Milestone.M1)
private val M2 = PendingCase(Milestone.M2)

/** ラウンド 1 にだけ [block] を AA のセッションで動かし、その戻り値を返す。 */
private fun <R> analyzeRound1(
    setup: me.tbsten.analysis.code.gen.testing.CodegenTestSpec.() -> Unit,
    block: KaSession.(AnalysisCodegenRoundContext) -> R,
): R {
    var out: Result<R>? = null
    val result =
        runNative {
            setup()
            native(
                processorProvider { ctx ->
                    if (ctx.round == 1) out = runCatching { analyze(ctx.sourceSet.module) { block(ctx) } }
                },
            )
        }
    check(out != null) { "Processor が呼ばれなかった: ${result.messages}" }
    return out!!.getOrThrow()
}

private fun cid(fqn: String) = ClassId(FqName(fqn.substringBeforeLast('.')), Name.identifier(fqn.substringAfterLast('.')))

/** 型を `kotlin.collections.List<kotlin.String>?` の形で書く（star は `*`、エラー型は `<error>`）。 */
private fun KaSession.text(type: KaType): String {
    val t = type.fullyExpandedType
    val q = if (t.isMarkedNullable) "?" else ""
    return when (t) {
        is KaErrorType -> "<error>"
        // Java の型（プラットフォーム型）は下限（非 null 側）で書く
        is KaFlexibleType -> text(t.lowerBound)
        is KaClassType -> {
            val args =
                t.typeArguments.map {
                    when (it) {
                        is KaStarTypeProjection -> "*"
                        is KaTypeArgumentWithVariance -> text(it.type)
                    }
                }
            t.classId.asFqNameString() + (if (args.isEmpty()) "" else args.joinToString(", ", "<", ">")) + q
        }
        // 型パラメーター（`T`・`T?`）は名前で書く
        is KaTypeParameterType -> t.name.asString() + q
        else -> t.toString() + q
    }
}

/** 名前が [className] のクラスのプロパティを「名前 → 型」で返す（型はこの KaSession の中でだけ使える）。 */
private fun KaSession.propsOf(
    ctx: AnalysisCodegenRoundContext,
    className: String,
): Map<String, KaType> {
    val cls = ctx.allFiles.flatMap { it.collectDescendantsOfType<KtClassOrObject>() }.first { it.name == className }
    return (cls.symbol as KaClassSymbol)
        .memberScope.callables
        .filterIsInstance<KaPropertySymbol>()
        .associate { it.name.asString() to it.returnType }
}

// 5.4 AA ネイティブな解析能力（ANA）のうち I のケース
class AnalysisCapabilityIntegrationTest : IntegrationSpec({
    case("ANA-02", "ライブラリ（JAR / klib）の宣言と型を解決できる") {
        // JAR: テストの classpath（inheritClassPath）にある kotest と JDK。klib は KMP-07（E2E）で見る
        val (members, jdk) =
            analyzeRound1({ kotlin("a/A.kt", "package a\nclass A") }) {
                val matcher = findClass(cid("io.kotest.matchers.Matcher"))!!
                val test = matcher.memberScope.callables(Name.identifier("test")).single()
                val chm = findClass(cid("java.util.concurrent.ConcurrentHashMap"))!!
                listOf(matcher.classKind.name, text(test.returnType)) to (chm.origin == KaSymbolOrigin.JAVA_LIBRARY)
            }
        members shouldBe listOf("INTERFACE", "io.kotest.matchers.MatcherResult")
        jdk shouldBe true
    }

    case("ANA-03", "Java ソースの宣言を KaSymbol として扱える") {
        val seen =
            analyzeRound1({
                kotlin("a/A.kt", "package a\nclass A")
                java(
                    "j/Person.java",
                    "package j;\npublic class Person {\n  public String getName() { return \"\"; }\n  public static int count;\n}",
                )
            }) { ctx ->
                val person = findClass(cid("j.Person")) as KaNamedClassSymbol
                listOf(
                    person.origin.name,
                    person.memberScope
                        .callables(Name.identifier("getName"))
                        .single()
                        .let { text(it.returnType) },
                    person.staticMemberScope
                        .callables(Name.identifier("count"))
                        .single()
                        .let { text(it.returnType) },
                    ctx.allJavaFiles.single().name,
                )
            }
        seen shouldBe listOf("JAVA_SOURCE", "kotlin.String", "kotlin.Int", "Person.java")
    }

    case("ANA-04", "ジェネリクス・型エイリアス・nullable・star projection・関数型を解決できる") {
        val types =
            analyzeRound1({
                kotlin(
                    "a/Types.kt",
                    """
                    package a
                    typealias Names = List<String>
                    class Box<T : Comparable<T>>(val value: T)
                    class Holder(
                        val generic: Map<String, List<Int?>>,
                        val alias: Names,
                        val nullable: Box<String>?,
                        val star: List<*>,
                        val fn: (Int, String) -> Boolean,
                        val suspendFn: suspend () -> Unit,
                    )
                    """,
                )
            }) { ctx ->
                val holder =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtClassOrObject>()
                        .single { it.name == "Holder" }
                val props =
                    (holder.symbol as KaClassSymbol)
                        .memberScope.callables
                        .filterIsInstance<org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol>()
                props.associate { it.name.asString() to text(it.returnType) } +
                    (
                        "fnIsFunctionType" to
                            ((props.single { it.name.asString() == "fn" }.returnType as? KaFunctionType)?.parameterTypes?.size.toString())
                    ) +
                    (
                        "suspend" to (
                            (
                                props
                                    .single {
                                        it.name.asString() == "suspendFn"
                                    }.returnType as? KaFunctionType
                            )?.isSuspend.toString()
                        )
                    )
            }
        types["generic"] shouldBe "kotlin.collections.Map<kotlin.String, kotlin.collections.List<kotlin.Int?>>"
        types["alias"] shouldBe "kotlin.collections.List<kotlin.String>"
        types["nullable"] shouldBe "a.Box<kotlin.String>?"
        types["star"] shouldBe "kotlin.collections.List<*>"
        types["fn"] shouldBe "kotlin.Function2<kotlin.Int, kotlin.String, kotlin.Boolean>"
        types["fnIsFunctionType"] shouldBe "2"
        types["suspend"] shouldBe "true"
    }

    case("ANA-05", "アノテーション引数（ネスト、配列、enum、KClass、repeatable、use-site target）を読める") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Ann.kt",
                    """
                    package a
                    import kotlin.reflect.KClass
                    enum class Level { LOW, HIGH }
                    annotation class Inner(val name: String)
                    @Repeatable annotation class Tag(val value: String)
                    annotation class Full(val inner: Inner, val names: Array<String>, val level: Level, val type: KClass<*>)
                    @Target(AnnotationTarget.FIELD) annotation class OnField

                    @Full(inner = Inner("n"), names = ["x", "y"], level = Level.HIGH, type = String::class)
                    @Tag("a") @Tag("b")
                    class Target(@field:OnField val p: Int)
                    """,
                )
            }) { ctx ->
                val target = findClass(cid("a.Target"))!!
                val full = target.annotations[cid("a.Full")].single()
                val args = full.arguments.associate { it.name.asString() to it.expression }
                val inner = (args.getValue("inner") as KaAnnotationValue.NestedAnnotationValue).annotation
                val names =
                    (
                        args.getValue(
                            "names",
                        ) as KaAnnotationValue.ArrayValue
                    ).values.map { (it as KaAnnotationValue.ConstantValue).value.value }
                val level = (args.getValue("level") as KaAnnotationValue.EnumEntryValue).callableId?.callableName?.asString()
                val type = (args.getValue("type") as KaAnnotationValue.ClassLiteralValue).classId?.asFqNameString()
                val tags =
                    target.annotations[
                        cid(
                            "a.Tag",
                        ),
                    ].map { (it.arguments.single().expression as KaAnnotationValue.ConstantValue).value.value }
                val ctorParam =
                    ctx.allFiles.single().collectDescendantsOfType<org.jetbrains.kotlin.psi.KtParameter>().single {
                        it.name ==
                            "p"
                    }
                val useSite =
                    ctorParam.annotationEntries
                        .single()
                        .useSiteTarget
                        ?.getAnnotationUseSiteTarget()
                        ?.name
                listOf(
                    (inner.arguments.single().expression as KaAnnotationValue.ConstantValue).value.value,
                    names,
                    level,
                    type,
                    tags,
                    useSite,
                )
            }
        seen shouldBe listOf("n", listOf("x", "y"), "HIGH", "kotlin.String", listOf("a", "b"), "FIELD")
    }

    case("ANA-06", "未解決参照などエラーを含むソースでも解析が落ちず、エラー型として扱える") {
        var processed = false
        val types =
            analyzeRound1({
                kotlin("a/Broken.kt", "package a\nclass Broken(val missing: DoesNotExist, val ok: Int) {\n  fun f() = undefinedCall()\n}")
            }) { ctx ->
                processed = true
                val cls =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtClassOrObject>()
                        .single()
                val props =
                    (cls.symbol as KaClassSymbol)
                        .memberScope.callables
                        .filterIsInstance<org.jetbrains.kotlin.analysis.api.symbols.KaPropertySymbol>()
                val call =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtCallExpression>()
                        .single()
                props.associate { it.name.asString() to text(it.returnType) } +
                    ("call" to (call.resolveToCall() == null || call.expressionType is KaErrorType).toString())
            }
        processed shouldBe true
        types shouldBe mapOf("missing" to "<error>", "ok" to "kotlin.Int", "call" to "true")
    }

    case("ANA-07", "構文だけの処理（PSI）と意味解析（AA）を同じ Processor で混ぜて使える") {
        val seen =
            analyzeRound1({
                kotlin("a/Mix.kt", "package a\nclass Mix {\n  fun twice(x: Int) = x * 2\n  fun name() = \"n\"\n}")
            }) { ctx ->
                // PSI で関数を集め（構文）、AA で戻り値の型を推論する（意味）
                ctx.allFiles
                    .single()
                    .collectDescendantsOfType<KtNamedFunction>()
                    .filter { it.typeReference == null }
                    .associate { it.name!! to text(it.symbol.returnType) }
            }
        seen shouldBe mapOf("twice" to "kotlin.Int", "name" to "kotlin.String")
    }

    case("ANA-08", "対応する各 Kotlin バージョンの言語機能（context parameters、value class、sealed interface、data object など）を含むソースを解析できる") {
        // context parameters はコンパイラフラグが要るため GRD-06（Gradle のフラグが解析に反映される）で見る
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Features.kt",
                    """
                    package a
                    @JvmInline value class Id(val raw: Long)
                    sealed interface Shape
                    data object Empty : Shape
                    data class Circle(val r: Double) : Shape
                    enum class Dir { N, S }
                    fun Shape.area(): Double = when (this) { Empty -> 0.0; is Circle -> r * r }
                    """,
                )
            }) {
                val id = findClass(cid("a.Id")) as KaNamedClassSymbol
                val shape = findClass(cid("a.Shape")) as KaNamedClassSymbol
                val empty = findClass(cid("a.Empty")) as KaNamedClassSymbol
                val dir = findClass(cid("a.Dir")) as KaNamedClassSymbol
                listOf(
                    id.isInline,
                    shape.classKind == KaClassKind.INTERFACE && shape.modality == KaSymbolModality.SEALED,
                    shape.sealedClassInheritors.map { it.classId!!.shortClassName.asString() }.sorted() == listOf("Circle", "Empty"),
                    empty.classKind == KaClassKind.OBJECT && empty.isData,
                    dir.staticDeclaredMemberScope
                        .callables(Name.identifier("entries"))
                        .toList()
                        .isNotEmpty(),
                )
            }
        seen shouldBe listOf(true, true, true, true, true)
    }

    case("ANA-10", "KDoc とコメントを取得できる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Doc.kt",
                    """
                    package a
                    /**
                     * ユーザー。
                     * @property name 名前
                     */
                    class User(val name: String) {
                        // 行コメント
                        /* ブロックコメント */
                        fun f() = 1
                    }
                    """,
                )
            }) { ctx ->
                val cls =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtClassOrObject>()
                        .single()
                val kdoc = cls.docComment!!
                val comments =
                    cls
                        .collectDescendantsOfType<com.intellij.psi.PsiComment>()
                        .filter {
                            it !is org.jetbrains.kotlin.kdoc.psi.api.KDoc
                        }.map { it.text }
                listOf(
                    kdoc.getDefaultSection().getContent().trim(),
                    // ⭐️ @property は新しい section を始めるので、全 section から探す
                    kdoc
                        .getAllSections()
                        .firstNotNullOfOrNull { it.findTagByName("property") }
                        ?.getContent()
                        ?.trim(),
                    comments,
                )
            }
        seen shouldBe listOf("ユーザー。", "名前", listOf("// 行コメント", "/* ブロックコメント */"))
    }

    // ---- ここから: 候補 CB-4（型解決の観点別）と CB-5（エラーを含むソースの観点別）。M は「任意」（ADR-169） ----

    case("ANA-11", "ジェネリクス（境界・宣言側と使用側の variance・入れ子・型パラメーター）を解決できる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/G.kt",
                    """
                    package a
                    interface Source<out T>
                    interface Sink<in T>
                    class Box<T : Comparable<T>>(val value: T)
                    class Pair2<A, B>(val a: A, val b: B)
                    class Holder<E : Number>(
                        val nested: Map<String, List<Pair2<Int, String>>>,
                        val producer: Source<String>,
                        val projectedOut: MutableList<out Number>,
                        val projectedIn: MutableList<in Int>,
                        val element: E,
                        val elements: List<E>,
                    )
                    fun <T : CharSequence> firstOf(items: List<T>): T = items.first()
                    """,
                )
            }) { ctx ->
                val classes =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtClassOrObject>()
                        .associateBy { it.name }

                fun typeParameters(name: String) = (classes.getValue(name).symbol as KaNamedClassSymbol).typeParameters

                fun variance(
                    type: KaType,
                    index: Int,
                ) = ((type as KaClassType).typeArguments[index] as KaTypeArgumentWithVariance).variance.label
                val props = propsOf(ctx, "Holder")
                val firstOf =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtNamedFunction>()
                        .single { it.name == "firstOf" }
                        .symbol as KaNamedFunctionSymbol
                mapOf(
                    "nested" to text(props.getValue("nested")),
                    "producer" to text(props.getValue("producer")),
                    "projectedOut" to text(props.getValue("projectedOut")) + " " + variance(props.getValue("projectedOut"), 0),
                    "projectedIn" to text(props.getValue("projectedIn")) + " " + variance(props.getValue("projectedIn"), 0),
                    "element" to text(props.getValue("element")),
                    "elements" to text(props.getValue("elements")),
                    "boxBound" to typeParameters("Box").single().upperBounds.joinToString { text(it) },
                    "holderBound" to typeParameters("Holder").single().upperBounds.joinToString { text(it) },
                    "sourceVariance" to typeParameters("Source").single().variance.label,
                    "sinkVariance" to typeParameters("Sink").single().variance.label,
                    "firstOfReturn" to text(firstOf.returnType),
                    "firstOfBound" to
                        firstOf.typeParameters
                            .single()
                            .upperBounds
                            .joinToString { text(it) },
                )
            }
        seen shouldBe
            mapOf(
                "nested" to "kotlin.collections.Map<kotlin.String, kotlin.collections.List<a.Pair2<kotlin.Int, kotlin.String>>>",
                "producer" to "a.Source<kotlin.String>",
                "projectedOut" to "kotlin.collections.MutableList<kotlin.Number> out",
                "projectedIn" to "kotlin.collections.MutableList<kotlin.Int> in",
                "element" to "E",
                "elements" to "kotlin.collections.List<E>",
                "boxBound" to "kotlin.Comparable<T>",
                "holderBound" to "kotlin.Number",
                "sourceVariance" to "out",
                "sinkVariance" to "in",
                "firstOfReturn" to "T",
                "firstOfBound" to "kotlin.CharSequence",
            )
    }

    case("ANA-12", "型エイリアス（別名の別名・ジェネリック・関数型・nullable）を元の型まで展開でき、別名も取れる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Alias.kt",
                    """
                    package a
                    typealias Names = List<String>
                    typealias Strings = Names
                    typealias StrMap<V> = Map<String, V>
                    typealias Handler = (Int) -> Unit
                    typealias MaybeNames = Names?
                    class Holder(
                        val names: Names,
                        val strings: Strings,
                        val map: StrMap<Int>,
                        val handler: Handler,
                        val maybe: MaybeNames,
                    )
                    """,
                )
            }) { ctx ->
                val props = propsOf(ctx, "Holder")
                val expanded = props.mapValues { text(it.value) }
                val abbreviations =
                    props.mapValues {
                        it.value.abbreviation
                            ?.classId
                            ?.asFqNameString()
                    }
                val strings = findTypeAlias(cid("a.Strings"))!!
                mapOf(
                    "expanded" to expanded,
                    "abbreviations" to abbreviations,
                    // 別名そのものからも、右辺を最後まで展開した型が取れる
                    "aliasExpanded" to text(strings.expandedType),
                )
            }
        seen shouldBe
            mapOf(
                "expanded" to
                    mapOf(
                        "names" to "kotlin.collections.List<kotlin.String>",
                        "strings" to "kotlin.collections.List<kotlin.String>",
                        "map" to "kotlin.collections.Map<kotlin.String, kotlin.Int>",
                        "handler" to "kotlin.Function1<kotlin.Int, kotlin.Unit>",
                        "maybe" to "kotlin.collections.List<kotlin.String>?",
                    ),
                "abbreviations" to
                    mapOf(
                        "names" to "a.Names",
                        "strings" to "a.Strings",
                        "map" to "a.StrMap",
                        "handler" to "a.Handler",
                        "maybe" to "a.MaybeNames",
                    ),
                "aliasExpanded" to "kotlin.collections.List<kotlin.String>",
            )
    }

    case("ANA-13", "nullable（型・型引数・型パラメーター・関数型・Java のプラットフォーム型）を区別できる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Nullable.kt",
                    """
                    package a
                    class Holder<T>(
                        val plain: String,
                        val nullable: String?,
                        val itemNullable: List<String?>,
                        val listNullable: List<String>?,
                        val bothNullable: List<String?>?,
                        val param: T,
                        val paramNullable: T?,
                        val fn: (() -> Unit)?,
                    )
                    """,
                )
                java("j/J.java", "package j;\npublic class J {\n  public String name() { return \"\"; }\n}")
            }) { ctx ->
                val props = propsOf(ctx, "Holder")
                val platform =
                    findClass(cid("j.J"))!!
                        .memberScope
                        .callables(Name.identifier("name"))
                        .single()
                        .returnType as KaFlexibleType
                props.mapValues { text(it.value) } +
                    mapOf(
                        // Java の `String` は「null かもしれない」と「null ではない」の間（下限は非 null、上限は nullable）
                        "platformLower" to platform.lowerBound.isMarkedNullable.toString(),
                        "platformUpper" to platform.upperBound.isMarkedNullable.toString(),
                    )
            }
        seen shouldBe
            mapOf(
                "plain" to "kotlin.String",
                "nullable" to "kotlin.String?",
                "itemNullable" to "kotlin.collections.List<kotlin.String?>",
                "listNullable" to "kotlin.collections.List<kotlin.String>?",
                "bothNullable" to "kotlin.collections.List<kotlin.String?>?",
                "param" to "T",
                "paramNullable" to "T?",
                "fn" to "kotlin.Function0<kotlin.Unit>?",
                "platformLower" to "false",
                "platformUpper" to "true",
            )
    }

    case("ANA-14", "star projection（複数の型引数・境界つき・Array・in 側）を解決できる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Star.kt",
                    """
                    package a
                    class Box<T : Comparable<T>>(val v: T)
                    interface Sink<in T>
                    class Holder(
                        val list: List<*>,
                        val map: Map<String, *>,
                        val allStar: Map<*, *>,
                        val box: Box<*>,
                        val sink: Sink<*>,
                        val array: Array<*>,
                    )
                    """,
                )
            }) { ctx ->
                val props = propsOf(ctx, "Holder")
                val starCounts = props.mapValues { (it.value as KaClassType).typeArguments.count { a -> a is KaStarTypeProjection } }
                mapOf("text" to props.mapValues { text(it.value) }, "starCounts" to starCounts)
            }
        seen shouldBe
            mapOf(
                "text" to
                    mapOf(
                        "list" to "kotlin.collections.List<*>",
                        "map" to "kotlin.collections.Map<kotlin.String, *>",
                        "allStar" to "kotlin.collections.Map<*, *>",
                        "box" to "a.Box<*>",
                        "sink" to "a.Sink<*>",
                        "array" to "kotlin.Array<*>",
                    ),
                "starCounts" to mapOf("list" to 1, "map" to 1, "allStar" to 2, "box" to 1, "sink" to 1, "array" to 1),
            )
    }

    case("ANA-15", "関数型（レシーバー・suspend・nullable・戻り値が関数型）の引数・戻り値・レシーバーを取れる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Fn.kt",
                    """
                    package a
                    class Holder(
                        val plain: (Int, String) -> Boolean,
                        val receiver: String.(Int) -> Int,
                        val susp: suspend (Int) -> String,
                        val nullableFn: ((Int) -> Unit)?,
                        val curried: (Int) -> (String) -> Boolean,
                        val generic: (List<String>) -> Map<String, Int>,
                        val noArgs: () -> Unit,
                    )
                    """,
                )
            }) { ctx ->
                fun fnText(type: KaType): String {
                    val fn = type as KaFunctionType
                    val receiver = fn.receiverType?.let { text(it) + "." }.orEmpty()
                    val params = fn.parameterTypes.joinToString { text(it) }
                    val ret = fn.returnType.let { if (it is KaFunctionType) fnText(it) else text(it) }
                    val body = "${if (fn.isSuspend) "suspend " else ""}$receiver($params) -> $ret"
                    return if (fn.isMarkedNullable) "($body)?" else body
                }
                propsOf(ctx, "Holder").mapValues { fnText(it.value) }
            }
        seen shouldBe
            mapOf(
                "plain" to "(kotlin.Int, kotlin.String) -> kotlin.Boolean",
                "receiver" to "kotlin.String.(kotlin.Int) -> kotlin.Int",
                "susp" to "suspend (kotlin.Int) -> kotlin.String",
                "nullableFn" to "((kotlin.Int) -> kotlin.Unit)?",
                "curried" to "(kotlin.Int) -> (kotlin.String) -> kotlin.Boolean",
                "generic" to "(kotlin.collections.List<kotlin.String>) -> kotlin.collections.Map<kotlin.String, kotlin.Int>",
                "noArgs" to "() -> kotlin.Unit",
            )
    }

    case("ANA-16", "未解決の参照（import・アノテーション・スーパータイプ・型引数・関数の型）があっても、ほかの宣言は解決できる") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Unresolved.kt",
                    """
                    package a
                    import missing.pkg.Thing
                    @MissingAnnotation class Annotated
                    class Child : MissingBase()
                    class Holder(val a: Missing, val b: List<Missing>, val c: Thing, val ok: Int)
                    fun usesMissing(x: Missing): Missing = x
                    fun healthy(x: Int): String = x.toString()
                    """,
                )
            }) { ctx ->
                val file = ctx.allFiles.single()
                val classes = file.collectDescendantsOfType<KtClassOrObject>().associateBy { it.name }
                val functions = file.collectDescendantsOfType<KtNamedFunction>().associateBy { it.name }
                val props = propsOf(ctx, "Holder")
                val uses = functions.getValue("usesMissing").symbol
                val healthy = functions.getValue("healthy").symbol
                val child = classes.getValue("Child").symbol as KaClassSymbol
                mapOf(
                    "holder" to props.mapValues { text(it.value) },
                    "usesParam" to text(uses.valueParameters.single().returnType),
                    "usesReturn" to text(uses.returnType),
                    "healthy" to text(healthy.valueParameters.single().returnType) + " -> " + text(healthy.returnType),
                    // 解決できないスーパークラスはエラー型として見え、宣言そのものは取れる
                    "childIsClass" to (child.classKind == KaClassKind.CLASS).toString(),
                    "childSuperIsError" to child.superTypes.any { it is KaErrorType }.toString(),
                    "annotatedResolved" to (classes.getValue("Annotated").symbol as KaClassSymbol).classKind.name,
                )
            }
        seen shouldBe
            mapOf(
                "holder" to
                    mapOf(
                        "a" to "<error>",
                        "b" to "kotlin.collections.List<<error>>",
                        "c" to "<error>",
                        "ok" to "kotlin.Int",
                    ),
                "usesParam" to "<error>",
                "usesReturn" to "<error>",
                "healthy" to "kotlin.Int -> kotlin.String",
                "childIsClass" to "true",
                "childSuperIsError" to "true",
                "annotatedResolved" to "CLASS",
            )
    }

    case("ANA-17", "構文エラーのあるファイルがあっても、解析が落ちず、ほかのファイルは普通に解決できる") {
        var processed = false
        val seen =
            analyzeRound1({
                kotlin("a/Good.kt", "package a\nclass Good(val x: Int)")
                // 引数リストが閉じない・本体が途中で終わる
                kotlin("a/Bad.kt", "package a\nclass Bad(val n: Int) {\n    fun broken( {\n")
            }) { ctx ->
                processed = true
                val bad = ctx.allFiles.single { it.name == "Bad.kt" }
                val good = ctx.allFiles.single { it.name == "Good.kt" }
                val badClass = bad.collectDescendantsOfType<KtClassOrObject>().single()
                mapOf(
                    "badHasErrorElements" to bad.collectDescendantsOfType<com.intellij.psi.PsiErrorElement>().isNotEmpty().toString(),
                    "goodHasErrorElements" to good.collectDescendantsOfType<com.intellij.psi.PsiErrorElement>().isNotEmpty().toString(),
                    // 壊れたファイルの中でも、壊れていない部分（クラス名・コンストラクターの引数）は読める
                    "badClassName" to badClass.name,
                    "badClassProps" to
                        (badClass.symbol as KaClassSymbol).memberScope.callables.filterIsInstance<KaPropertySymbol>().joinToString {
                            it.name.asString() + ":" + text(it.returnType)
                        },
                    "goodProps" to propsOf(ctx, "Good").mapValues { text(it.value) }.toString(),
                )
            }
        processed shouldBe true
        seen shouldBe
            mapOf(
                "badHasErrorElements" to "true",
                "goodHasErrorElements" to "false",
                "badClassName" to "Bad",
                "badClassProps" to "n:kotlin.Int",
                "goodProps" to "{x=kotlin.Int}",
            )
    }

    case("ANA-18", "循環（スーパータイプ・型エイリアス・型パラメーターの境界）があっても、解析が止まらず落ちない") {
        var processed = false
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Cycle.kt",
                    """
                    package a
                    open class A : B()
                    open class B : A()
                    interface I1 : I2
                    interface I2 : I1
                    typealias X = Y
                    typealias Y = X
                    class Bounded<P : P>
                    class Use(val x: X, val a: A, val ok: Int)
                    """,
                )
            }) { ctx ->
                processed = true
                val classes =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtClassOrObject>()
                        .associateBy { it.name }

                // 循環の中でも、たどる操作が戻ってくること自体が確かめたいこと（無限ループ・StackOverflow にならない）
                fun supers(name: String) =
                    (classes.getValue(name).symbol as KaClassSymbol)
                        .defaultType.allSupertypes
                        .toList()
                        .size >= 0
                val bounded = (classes.getValue("Bounded").symbol as KaNamedClassSymbol).typeParameters.single()
                val props = propsOf(ctx, "Use")
                mapOf(
                    "superA" to supers("A").toString(),
                    "superI1" to supers("I1").toString(),
                    "boundReturns" to (bounded.upperBounds.size >= 0).toString(),
                    // 循環した別名はエラー型として扱われる。循環と無関係な宣言は影響を受けない
                    "aliasX" to text(props.getValue("x")),
                    "ok" to text(props.getValue("ok")),
                )
            }
        processed shouldBe true
        seen["ok"] shouldBe "kotlin.Int"
        seen["superA"] shouldBe "true"
        seen["superI1"] shouldBe "true"
        seen["boundReturns"] shouldBe "true"
        seen["aliasX"] shouldBe "<error>"
    }

    case("ANA-19", "エラー型が推論の結果・型引数・戻り値に伝わっても、ほかの宣言は壊れない") {
        val seen =
            analyzeRound1({
                kotlin(
                    "a/Propagate.kt",
                    """
                    package a
                    class Holder {
                        val inferred = missingCall()
                        val chained = missingCall().foo.bar
                        val mapped: Map<String, Missing> = emptyMap()
                        val fine = 1
                        fun f() = listOf(missingValue)
                        fun g(): Int = 2
                    }
                    """,
                )
            }) { ctx ->
                val holder =
                    ctx.allFiles
                        .single()
                        .collectDescendantsOfType<KtClassOrObject>()
                        .single()
                        .symbol as KaClassSymbol
                val props = propsOf(ctx, "Holder")
                val functions =
                    holder.memberScope.callables
                        .filterIsInstance<KaNamedFunctionSymbol>()
                        .associateBy { it.name.asString() }
                props.mapValues { text(it.value) } +
                    mapOf(
                        "f" to text(functions.getValue("f").returnType),
                        "g" to text(functions.getValue("g").returnType),
                    )
            }
        seen shouldBe
            mapOf(
                "inferred" to "<error>",
                "chained" to "<error>",
                "mapped" to "kotlin.collections.Map<kotlin.String, <error>>",
                "fine" to "kotlin.Int",
                "f" to "kotlin.collections.List<<error>>",
                "g" to "kotlin.Int",
            )
    }
})
