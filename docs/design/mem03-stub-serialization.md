# MEM-03: スタブ木を直列化して持ち越しから外す（計画）

状態: 実装済み（ADR-156）。ADR-155 の続き、2026-12-07。目的は MEM-03（ピークヒープ B ≦ K）を毎回通すこと。

## 現状

- 持ち越す解析環境は約 25MB（F-LARGE-1000）。うちソースのスタブ木が約 12MB で、枝刈りは AST との結び付けで壊れるため削れない
- 全件 Bench で B の GC 後の使用量は K より約 10MB 多い。直列化で約 10MB 減らせる見込み

## やること

1. 計測だけの試作: 1,000 ファイルのスタブ木を `IStubElementType.serialize` / `deserialize`（`StubOutputStream` と文字列の列挙は自前のメモリ内）で往復し、バイト数と戻す時間を測る。**戻す時間が全件ビルドの 5% を超えるなら中止**し ADR に書く
2. release で、変更の無いファイルのスタブ木を byte[] にして、`PsiFileImpl` のスタブ木と、宣言の索引（`IncrementalKotlinDeclarationProviderFactory` の最初の Entry）を捨てる
3. 次のビルドの準備で、byte[] から `KotlinFileStubImpl` を戻し `PsiFileImpl.setStubTree`（`KotlinStandaloneIndexBuilder` も同じメソッドをリフレクションで呼ぶ）で付けてから索引を作り直す。パースとスタブ構築は払わない
4. 版が変わって見つからないときは何もしない（今の持ち越しのまま）

## 通す条件（R-01 のとおり緩めない）

- PERF-05 の 4 つ（modify / add / delete / dependency）が今より悪化しない。悪化したら戻す
- MEM-03 の GC 後の使用量が約 10MB 減る
- `PersistentAnalysisEnvironmentTest`・RW-ALL-I1（`rw-incremental`）が通る（AST を読み込んだファイルの扱いに注意。ADR-153）

## 実装のメモ（ADR-156）

- 実装は `StubCompactor`（直列化・復元）と `AaSession.shrinkForIdle` / `restoreAfterIdle`。借りる側は `StandaloneAnalysisEnvironment.openSession`
- 木の有無は `greenStubTree` ではなく `derefStub()` で見る（`greenStubTree` は木が無いと AST・ソースから作り直す）
- 組み込み型の索引は `prepareAllFiles` でソースと別の provider にして、ソースの分だけ外す・作り直す
