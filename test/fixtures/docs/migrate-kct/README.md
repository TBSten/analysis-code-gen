# test/fixtures/docs/migrate-kct

docs サイトの「kotlin-compile-testing から移る」（`docs/site/src/content/docs/testing/advanced.mdx`）のコード例の出所。

| ディレクトリ | 中身 |
|---|---|
| `before` | 本家の kotlin-compile-testing（kctfork）で KSP の Processor をテストする |
| `after` | 同じテストを `TestEngine.Ksp2` の `runCodegenTest` に替えたもの |

TST-08 の E2E が両方を流し、同じ件数のテストが通ること、`after` に本家への依存が残っていないことを確かめる。
このディレクトリはリポジトリのビルドには入らない。
