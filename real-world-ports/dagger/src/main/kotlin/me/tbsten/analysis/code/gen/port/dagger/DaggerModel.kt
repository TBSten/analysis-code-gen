package me.tbsten.analysis.code.gen.port.dagger

import com.squareup.javapoet.ClassName
import com.squareup.javapoet.TypeName
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtFile

// 宣言の読み取り（DaggerResolver.kt）が作る値。AA のシンボルは持たず、`analyze { }` の外でもグラフの解決と生成に使える。

/** Java から見た名前つきの値（コンストラクタ・@Provides のパラメータ、@BindsInstance のパラメータ）。型は Java の型（`Long` は `long`）。 */
internal class Param(
    val name: String,
    val type: TypeName,
)

/** 束縛の鍵。Java の型を箱に入れた文字列（`long` と `Long` を同じ束縛として扱う）。 */
internal fun TypeName.key(): String = box().toString()

/** `@Inject constructor` を持つクラス。 */
internal class InjectClass(
    val name: ClassName,
    val params: List<Param>,
    val scope: ClassName?,
    val file: KtFile,
    val psi: KtClassOrObject,
)

/** `@Module` の `@Provides` メソッド。[moduleIsObject] は Kotlin の `object`（Java からは `INSTANCE` 経由で呼ぶ）。 */
internal class ProvidesMethod(
    val module: ClassName,
    val moduleIsObject: Boolean,
    val name: String,
    val params: List<Param>,
    val returns: TypeName,
    val scope: ClassName?,
    val file: KtFile,
)

/** `@Binds` の抽象メソッド（[impl] を [returns] として使えるようにする別名）。コードは生成しない。 */
internal class BindsMethod(
    val module: ClassName,
    val name: String,
    val impl: Param,
    val returns: TypeName,
    val file: KtFile,
)

/** コンポーネントの provision メソッド（Kotlin のプロパティなら getter）。 */
internal class EntryPoint(
    val javaName: String,
    val type: TypeName,
)

/** `@Component.Factory` の interface とその `create` メソッド。パラメータは全部 `@BindsInstance`。 */
internal class Creator(
    val name: ClassName,
    val methodName: String,
    val params: List<Param>,
)

internal class ComponentModel(
    val name: ClassName,
    val scope: ClassName?,
    val modules: List<ClassName>,
    val entryPoints: List<EntryPoint>,
    val creator: Creator?,
    val file: KtFile,
    val psi: KtClassOrObject,
)
