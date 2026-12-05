# AA 解析環境（ADR-009・010・060・140・143・144）

`analysis-code-gen-analysis-engine` の `StandaloneAnalysisEnvironmentFactory` を使う・直すときの決まり。理由は ADR-060（共有フォルダ `pm/adr/`）。

## 守ること

- 環境は実行単位ごとに 1 つ作り、ラウンドをまたいで使う。終わったら `close()` する（MEM-01 が Project の回収を見る）
- モジュールは SourceSet 1 つにつき 1 つ（`ModuleId` = SourceSet 名）。dependsOn は `addDependsOnDependency`
- 生成物は `applyChanges` の `added` で渡す。追加だけなら既存の PSI はそのまま。`modified` / `removed` を含むと環境を作り直すので、前の KtFile・KaSymbol は持ち越さない
- Gradle の Worker（`EngineEntryPoint`）だけは `StandaloneAnalysisEnvironmentFactory.persistent()` を使い、同じ daemon の次のビルドにもセッション（`AaSession`）を持ち越す（ADR-140）。使い回すのは実行単位の入力（ソースの SHA-256・クラスパス・Compilation・SourceSet）が前回と完全に同じときだけで、返すときに生成物を外して最初のソースの状態に戻す。`modified` / `removed` を含む `applyChanges`・Java の生成物・失敗した実行単位は持ち越さない（`invalidate()`）。CLI・テストは持ち越さない
- ソースの Kotlin だけが変わったときは、持ち越した環境を作り直さず `AaSession.updateSources` で中を更新する（ADR-143）。変更・削除したファイルは宣言 provider から除外し（`exclude`）、新しい中身は別の provider で足す。Java・kts の変更、大きな変更、8 回の更新のあとは作り直す。クラスパスのうち jar・ビルドの下のクラス出力ディレクトリだけが変わったときは、そのクラスパスのセッションだけを捨て、共有している jar の目次もその jar のぶんだけ捨てる（`invalidateJars`。klib・JDK が変わったら全部閉じる）
- Gradle plugin は、エンジンの ClassLoader を新しく作ったとき、読むクラスを裏のスレッドで先に定義する（cold start の短縮。ADR-144、一覧は `engine-preload-classes.txt`、作り方は `scripts/preload/`、`ACG_PRELOAD=false` で切る）
- 持ち越しの鍵に入れるものを足す（解析結果が変わる入力を増やす）ときは `SessionCache.Key` / `Snapshot` も直す。入れ忘れると、古い解析環境を使い回す静かな誤りになる
- KSP2 から写したファイル（`Ported-From` の行があるもの）を直したら `Modifications` に書き足す
- AA を動かす実行時の一式は bundle `aa-runtime`（`gradle/libs.versions.toml`）だけで管理する。足りない JAR はここに足す
- `kotlinx.coroutines.internal.intellij.IntellijCoroutines` は IntelliJ のための代替クラス。JetBrains 版 coroutines と一緒に載せない
- AA をテストから直接使うモジュールは、`aa-runtime` を実行時クラスパスの先頭に置く（kotlin-compiler-embeddable と `org.jetbrains.kotlin.cli.*` がぶつかる。engine-tests の `build.gradle.kts`）
