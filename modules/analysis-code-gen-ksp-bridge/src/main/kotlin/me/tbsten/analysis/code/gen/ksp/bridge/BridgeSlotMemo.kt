package me.tbsten.analysis.code.gen.ksp.bridge

import me.tbsten.analysis.code.gen.ksp.bridge.common.MemoizedSequence
import me.tbsten.analysis.code.gen.ksp.bridge.common.memoized
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * KS 実装（KSFunctionDeclaration など）の遅延計算の結果を、プロパティごとに `Lazy` とラムダを作らず、1 つの配列に持つ土台（MEM-03）。
 *
 * `by lazy { }` は、プロパティ 1 つにつき `SynchronizedLazyImpl`（24B）と初期化のラムダ（16B 以上）をオブジェクトの生成時に作る。
 * 1000 ファイルの処理で KS 実装が数万個でき、Lazy だけで約 95 万個・約 38MB がラウンドの間ずっと生きていた。
 * [memo] は、初めて読まれたときだけ配列（[slotCapacity] 個）を作り、結果を入れる。読まれないプロパティは何も持たない。
 *
 * - 結果は 1 度だけ計算する（`lazy` の SYNCHRONIZED と同じ。計算中の例外は保存せず、次の読み出しでもう一度計算する）
 * - 結果が null でも保存する
 * - スロット番号は、継承でつながるクラスのあいだで重ならないようにする（基底クラスが 0〜、サブクラスはその続き）
 */
abstract class BridgeSlotMemo {
    /** 配列の大きさ。継承でつながるクラスが使うスロット番号の最大値 + 1 以上にする。 */
    protected open val slotCapacity: Int get() = 32

    @Volatile
    private var slots: AtomicReferenceArray<Any?>? = null

    @PublishedApi
    internal fun slotGet(slot: Int): Any? = slots?.get(slot) ?: UNSET

    @PublishedApi
    internal fun slotPut(
        slot: Int,
        value: Any?,
    ) {
        val array = slots ?: AtomicReferenceArray<Any?>(slotCapacity).also { slots = it }
        array.set(slot, value ?: NULL)
    }

    /** [slot] の結果を返す。まだ無ければ [compute] で計算して入れる。 */
    @Suppress("UNCHECKED_CAST")
    protected inline fun <T> memo(
        slot: Int,
        compute: () -> T,
    ): T {
        val cached = slotGet(slot)
        if (cached !== UNSET) return (if (cached === NULL) null else cached) as T
        synchronized(this) {
            val again = slotGet(slot)
            if (again !== UNSET) return (if (again === NULL) null else again) as T
            val value = compute()
            slotPut(slot, value)
            return value
        }
    }

    /** [memo] の結果が Sequence のとき、何度たどっても 1 度だけ計算する形（[lazyMemoizedSequence] の置き換え）。 */
    protected inline fun <T> memoSequence(
        slot: Int,
        crossinline initializer: () -> Sequence<T>,
    ): Sequence<T> =
        memo(slot) {
            val value = initializer()
            if (value is MemoizedSequence<T>) value else value.memoized()
        }

    @PublishedApi
    internal companion object {
        /** スロットがまだ空（配列の要素が null）を表す。 */
        @JvmField
        val UNSET = Any()

        /** 結果が null だったことを表す。 */
        @JvmField
        val NULL = Any()
    }
}
