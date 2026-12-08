# analysis-code-gen

Kotlin Analysis API を直接使うコード生成基盤（KSP2 の代替を目指す）。Native Processor と KSP Bridge は動いていて、テストケースのほぼすべてが通っている（件数は進捗レポートが出す）。Maven Central への公開はまだしていない。

## モジュール

| モジュール | 公開 | 役割 |
|---|---|---|
| `analysis-code-gen-processor-api` | 公開 | Native Processor 向け API |
| `analysis-code-gen-gradle-plugin` | 公開 | KGP / AGP 統合 |
| `analysis-code-gen-testing` | 公開 | kct fork を使ったテストフレームワーク |
| `analysis-code-gen-ksp-bridge-api` | 公開 | KSP Bridge の公開部分（Hybrid Processor など） |
| `analysis-code-gen-project-model` | 内部 | SourceSet / Compilation / 依存のモデル |
| `analysis-code-gen-engine-spi` | 内部 | Bridge などが共通実行基盤に参加する SPI |
| `analysis-code-gen-analysis-engine` | 内部 | AA 環境・Module Graph・キャッシュ無効化 |
| `analysis-code-gen-incremental-engine` | 内部 | 増分処理 |
| `analysis-code-gen-processing-engine` | 内部 | ラウンド実行・生成物管理 |
| `analysis-code-gen-ksp-bridge` | 内部 | KSP API の AA 実装（KSP2 から移植） |
| `analysis-code-gen-cli` | 内部 | Gradle に依存しない実行 |
| `benchmarks` / `e2e-tests` / `ksp-compatibility-tests` | テスト | 性能・E2E・KSP 互換 |
| `engine-tests` | テスト | エンジン内部（AA の型）に触れる I / U テスト。CI でだけコンパイルできる（ADR-034） |
| `pbt` | テスト | PBT 基盤（Arb・縮小・seed・試行数の自動調整、ADR-022） |
| `differential` | テスト | 三者差分ハーネス（K / B / N・正規化・K 結果キャッシュ、ADR-023） |
| `test-processors:core` / `:ksp` / `:native` | テスト | テスト用 Processor TP-*（`test/processors/README.md`） |
| `architecture-test` | テスト | katachi によるファイルの置き場所の定義と検査（ADR-041） |

境界は ADR-012〜017 で確定する（設計文書 16 章の案が元）。

## ディレクトリ構成

```text
modules/               製品のモジュール analysis-code-gen-*（公開・内部）
test/                  テスト・検査用のモジュール（Gradle 名との対応は settings.gradle.kts の testModuleDirs）
  e2e/ engine/ differential/ pbt/ foundation/ quality/ ksp-compat/ bench/ architecture/
  processors/ real-world-ports/ fixtures/（フィクスチャ。独立した Gradle ビルド）
test/porting/               移植元の固定と出所記録
build-logic/ gradle/   ビルドの共通設定・バージョン
scripts/ docs/         CI・検査の script、設計メモと docs サイト
```

## ビルド

JDK 21 で `./gradlew build`。生成物は JVM 17 向け。共通設定は `build-logic/` の convention plugin（`acg.jvm` / `acg.library` / `acg.gradle-plugin`）、バージョンは `gradle/libs.versions.toml`。

## CI

PR ごとの CI、夜間の全 Kotlin 版マトリクス、上流 Kotlin の検知、docs のデプロイがある。中身と、ブランチ保護・Pages などの GitHub 側の設定手順は [.github/CI.md](.github/CI.md)。

## 開発の進め方

- 変更は branch → PR → CI が緑ならマージ（AI Agent が自分でマージしてよい）
- テストを弱める変更は禁止。Agent 向けのルールは `CLAUDE.md` と `.claude/rules/`、繰り返す手順は `.claude/skills/`
- ライセンス: Apache License 2.0
