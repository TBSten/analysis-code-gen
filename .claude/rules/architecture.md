# ファイルの置き場所（katachi、ACG-50、ADR-041）

どの種類のファイルをどこに置くかは `architecture-test/` の `architecture { }` 定義が唯一の一覧。定義に無いファイルは `:architecture-test:test`（`./gradlew build` と PR の CI に含まれる）で落ちる。

## 決まり

- **新しい種類のファイル・モジュール・ディレクトリを足す PR は、同じ PR で定義も直す**
- 違反を消すために定義を緩めない。何でも受ける Role（`"**" / "*"` だけのもの）や、無関係な Role へのパスの追加は禁止。そのファイルを説明できる Role を足すか、置き場所を直す
- 1 Role = 1 種類のファイル。Role の `summary` 1 文で中身を説明できなくなったら分ける。1 つの Role に違う拡張子のファイルを混ぜない（Kotlin とその設定ファイル・README などは別の Role にする）
- layout はモジュールのパスから書く（パッケージが入れ子のモジュールがあるため）。場所は広く（`**` や `*`）、種類はファイル名と中身で縛る。サンプル・フィクスチャの区分のディレクトリ名は列挙しない（ADR-119）
- ADR で移植・新しいモジュール・新しい種類のファイルを決めたら、実装に入る前に専用の Role を足す（ADR と同じ PR か直後）。KSP2 から写すコードを「Adapter の Role」にまとめて入れて、あとで分ける羽目にならないようにする
- 名前で種類が分かるように置く。テストは `*Test.kt` / `*Tests.kt`、テストの補助は `support/` か `*Support.kt`、定義のファイルは `*Group.kt`
- 定義は子 group ごとのファイル（`<group>/<sub>/<Sub>Group.kt`、パッケージ = ディレクトリ）。1 つの group の直下に Role を 8 個以上並べない（並ぶなら子 group に切る）。Role ごとにファイルは分けない（ADR-041）
- e2e-tests・engine-tests に新しい観点のパッケージを足すときは `PathSupport.kt` の `CASE_ASPECTS` に足す
- 独立した Gradle ビルド（フィクスチャ・PoC）の Gradle のファイルは `independentBuildFiles()` で書く。katachi の `gradle()` はルートのビルドだけを受け持つ

## 中身の規則（ktFileContent・fileConstraint）

- 製品・基盤のモジュールは「パッケージ = ディレクトリ」と、import の許可リストを持つ。許可リストは ADR-012 の依存方向そのもの（例: ksp-bridge はエンジンと engine-spi だけでやり取りする、incremental-engine と gradle-plugin は AA を import しない、e2e-tests は AA の型に触れない）。落ちたら依存の向きを直す。リストを広げるのは ADR を書いてから。JDK（`java.**`）・Kotlin 標準（`kotlin.**`）・`kotlinx.serialization.**` は定数（`JDK` など）で一括で許し、守るのは AA・エンジン・KSP・Gradle にどこが依存しないか（ADR-119）
- ケーステストのファイルには `UnitSpec` などケースの基底クラスを継承したクラスが要る
- 上流から写したファイル（`testing-kct`・KSPT）は `// Ported-From:` が要る。モジュールの `build.gradle.kts` は `id("acg.*")` が要る

## コマンド

```bash
./gradlew :architecture-test:test --console=plain -Dkatachi.maxViolations=all   # 検査（違反を全部出す）
./gradlew :architecture-test:katachiDocs   # Role ごとの説明を architecture-test/build/katachi/docs に生成
katachi lint                               # Role の分け方の点検（失敗にはしない）
```

定義を直す PR では `katachi lint` も走らせ、指摘は直すか、残す理由を PR 本文に書く（lint は失敗にならないので CI には入れない）。CLI の無い環境（クラウドなど）では PR 本文に「lint 未実行」と書き、人が手元で走らせる。

定義の直し方・違反の直し方は katachi skill（`.claude/skills/katachi`、`add-and-update` / `fix-violations`）に従う。skill は `gh skill install TBSten/katachi katachi --agent claude-code --pin <版>` で入れたもので、手で直さず katachi の版と一緒に `gh skill update` で上げる。katachi の版上げは skill の upgrade 手順で行い、scaffold が書いた `architecture-test/build.gradle.kts` は手で書き換えない。
