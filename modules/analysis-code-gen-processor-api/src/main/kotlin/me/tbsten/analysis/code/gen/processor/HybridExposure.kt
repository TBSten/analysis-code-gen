package me.tbsten.analysis.code.gen.processor

/**
 * Processor のコードが `KaSymbol` / `KaType` を手に入れうるか（Hybrid API を使ったか）の印（ADR-101）。
 *
 * KSP Bridge 上の Processor が AA の値を手に入れる道は、Hybrid API の `withAnalysis` だけ。
 * `withAnalysis` を一度も通っていなければ、Processor が `analyze { }` の外で持ち出した値を使うことは起きないので、
 * `analyze { }` の外での利用の検出（LIF-02、HYB-03）で呼び出し元を調べる費用（スタックの走査。1,000 ファイルで約 60 万回）を払わなくてよい。
 * 一度立てたら下ろさない（遅くなる方向にだけ動く）。
 */
@InternalAnalysisCodegenApi
public object HybridExposure {
    @Volatile
    private var exposed: Boolean = false

    /** Hybrid API を通って、Processor に AA の値が渡りうる状態か。 */
    public val isExposed: Boolean get() = exposed

    /** Hybrid API の入口から呼ぶ。 */
    public fun markExposed() {
        exposed = true
    }
}
