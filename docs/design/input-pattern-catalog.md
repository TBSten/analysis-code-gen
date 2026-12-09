# 入力パターンカタログ（実装者向け）

決定の理由と代替案は ADR-020（共有フォルダ `pm/adr/ADR-020-input-pattern-catalog.md`）。データと script は [`test/quality/catalog/`](../../test/quality/catalog/README.md)。三者差分テスト全体の設計は共有フォルダの `test/quality/pbt-differential-design.md`（2 章・4 章）。

## 何をするものか

三者差分テストに渡す「利用者の入力コード」を、ランダムな Kotlin ではなく、実際に書かれるパターンの集まりから作る。カタログに無い入力は生成されないので、カタログの網羅がそのまま検証の網羅になる。

```mermaid
flowchart LR
  T["① Processor リポジトリのテスト<br>cream golden・Moshi・Koin examples"] --> IMP["catalog.py import-*<br>（固定コミット）"]
  R["② 実プロジェクト<br>processors.toml の [[project]]"] --> IMP
  O["③ 自作<br>網羅表の穴を見て書く"] --> PAT
  IMP --> PAT["patterns/*.kt<br>1 パターン 1 ファイル"]
  PAT --> IDX["index.json<br>タグ・シャード・期待結果"]
  PAT --> COV["coverage.md<br>次元ごとの網羅表"]
  IDX --> EX["Exhaustive<br>（決定的な網羅層）"]
  IDX --> ARB["Arb&lt;UserProject&gt;<br>（ランダム層 + edgecases）"]
```

## 2026-11-26 時点の中身

| 対象 | ① テスト | ② 実プロジェクト | ③ 自作 | 計 |
|---|---:|---:|---:|---:|
| 共通の背景コード（CMN） | 0 | 0 | 10 | 10 |
| cream.kt（CRM） | 511 | 78 | 4 | 593 |
| Moshi（MSH） | 135 | 38 | 4 | 177 |
| Koin（KOI） | 9 | 53 | 14 | 76 |

必須の値 157 個はすべて 1 件以上のパターンで覆った。最新の数字は [coverage.md](../../test/quality/catalog/coverage.md)。kotlin-inject・Dagger・Room は、オプションが効く専用パターンを自作（③）で持つ（ID 接頭辞 KIN・DAG・ROM、ADR-162。Room 3 は RMT）。取り込む源（①②）はまだ無い。

## kotest からの使い方

読み込み口は `index.json` だけにする。パターンのソースは `path` から読む。下は PBT 基盤（ACG-40）で作る API の形の決め打ち。

```kotlin
val catalog = PatternCatalog.load()                     // test/quality/catalog/index.json
val usable = catalog.patterns.filter { it.status != Status.Rejected }

// 決定的な網羅層: 1 時間ごとに 24 分割の区画を回す。版ごとの一巡は 版の数 × 24 時間の窓の中に全区画の記録がそろうこと（ADR-055・158）
// ⭐️ シャードは ID の CRC32 % 24。index.json に書いてある
val exhaustive = Exhaustive.collection(usable.filter { it.shard == hourOfDay % 24 })

// ランダム層: Processor の組に合うパターンを 1〜3 個 + 背景コード 0〜2 個で 1 プロジェクトにする
fun Arb.Companion.userProject(set: ProcessorSet): Arb<UserProject> = arbitrary(
    edgecases = usable.filter { it.fits(set) }.map { UserProject.of(it) },   // 1 パターンだけの入力
) { rs -> UserProject.compose(pickPrimary(set, rs), pickBackground(rs)) }
```

組み立ての規則（`UserProject.compose`）:

- `PROCESSORS` が Processor の組に含まれるパターンだけを選ぶ。`*` の背景コードはどの組にも混ぜてよい
- `EXPECT: error` / `compile-error` のパターンは 1 プロジェクトに 1 個まで。混ぜたら全体の期待結果はそのエラーになる
- 宣言するパッケージがぶつかるパターンは混ぜない（付け替えはしない。ADR-073）
- `OPTIONS` があるパターンは、その組を優先して使う。組の違うパターンは混ぜない（ADR-073）。無ければ `Arb<Options>` から引く
- `CONFLICTS` に挙げた Processor が組に居るとき、ランダム層はそのパターンを使わない（`composesWith`。`verified` は `PROCESSORS` だけで K に通した結果のため。網羅層は `fits` のまま。ADR-172）
- 縮小（shrinking）はパターン単位、次にファイル単位で外していく

## パターンの状態と K での確認

①② の取り込みは、ファイル単体を抜き出すので、そのままではコンパイルできないものがある。そこで状態を 3 つに分ける。

| 状態 | 意味 | Arb に使うか |
|---|---|---|
| `candidate` | まだ K（KSP2）で動かしていない | 決定的な網羅層だけで使い、K の結果で状態を決める |
| `verified` | K の結果が `EXPECT` どおり。K の出力を期待値として記録した | 使う |
| `rejected` | K の結果が `EXPECT` と違う（依存が足りない・固定版の既知の不具合など）。`NOTE` に理由 | 使わない。網羅表でも数えない |

状態の書き換えは次の 2 段で行い、PR で人が確かめる（ACG-68、ADR-072）。

網羅率の合格条件（必須の値が 100%）は、M1 以降は `verified` だけで数える。数字は `coverage.md` の 2 節。

```sh
./gradlew :e2e-tests:verifyCatalog -Pacg.catalog.out=/tmp/k.tsv      # 全パターンを K で動かす（止まっても同じコマンドで続きから。Google Maven が要る）
# CI なら手で起動する workflow verify-catalog（結果は branch catalog-verified/run-<ID> に出る）
python3 test/quality/catalog/scripts/catalog.py apply-k /tmp/k.tsv           # verified / rejected と NOTE を書き、index を作り直す
```

- 判定は XD-02 のアサーションと同じ（`ok`・`warning` はビルドが通る、`error`・`compile-error` は失敗して `EXPECT_MESSAGE` を含む）。入力も XD-02 と同じ `toDiffInput` で作る
- main 以外の SourceSet を含む KMP の配置は、Gradle フィクスチャ（TestKit）で K に実際にビルドさせて判定する（ADR-167。Room もここ）。Android の SourceSet は SDK のある環境（CI の `verify-catalog.yml`）だけで、無い環境と test の SourceSet は candidate のまま残す
- 動く Processor は cream・Moshi・Koin・kotlin-inject・Dagger・Room。ランダム層（XD-02）は同じプロセス内の K で流すので、SourceSet が main だけの verified を使う
- ③ が rejected になったら、まず書き損じを直す。上流の不具合で落ちるものは rejected のまま、理由を NOTE に残す
- `-Pacg.catalog.ids=<ID,…>` で一部だけ、`-Pacg.catalog.verbose=true` で K の診断をすべて出す

## 取り込みの規則

| 出所 | 単位 | 取り込み方 |
|---|---|---|
| cream.kt ① | golden 1 個の入力 | `## Input` のコードを抜き出し、同じ入力は 1 つにまとめる。KSP options の既定値以外を `OPTIONS` に、`## Compiler output` があれば `EXPECT: error` |
| cream.kt ② | test モジュールのファイル | 外部の利用プロジェクトが無いので、KMP の統合テスト用モジュール（commonMain）で代える（ADR-019） |
| Moshi ① | processor テストの 1 関数 / 実行時テストの `@JsonClass` 宣言 1 個 | 前者はソース文字列と診断。後者は宣言と、同じファイル内で参照している宣言を一緒に取り出す |
| Koin ① | examples のサンプルモジュール 1 個 | テストソースを除いたモジュール丸ごと |
| ② 実プロジェクト | アノテーションを含むファイル 1 個 | 1 プロジェクト最大 30 件。新しいタグが増える順に選び、10 件を超えて増えなくなったら止める |

版を上げたら `processors.toml` のコミットを直して `catalog.py import-all` をやり直す。ID は `id-map.tsv` で固定されるので、同じ出所は同じ ID のまま残る。

## 網羅表の読み方

`coverage.md` は、次元（`dimensions.toml`）の値ごとに、その値を含むパターンの数を出所別に数える。タグは正規表現による自動付与と `TAGS` の手付けの和。正規表現は「その要素が入力にある」ことの目安で、厳密な構文解析ではない。

- ⚠️ が付いた値: 必須なのに 0 件。`catalog.py check` が失敗する
- 薄いところ: 必須で 1〜2 件しかない値。③ を足す候補
