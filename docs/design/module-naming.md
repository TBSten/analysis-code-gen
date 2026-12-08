# モジュールとパッケージの名前（ADR-042・044）

公開を見据えた名前の決まり。理由は ADR-042（共有フォルダ `pm/adr/`）。

## 守ること

- group は `me.tbsten.analysis.code.gen`。plugin ID は `me.tbsten.analysis.code.gen` の 1 つだけ（KSP の Processor があれば Bridge を自動で有効にする。ADR-050）
- 公開しうるモジュールは、モジュール名・ディレクトリ名・artifactId をそろえて `analysis-code-gen-<役割>` にする。ディレクトリは `modules/` の下（`settings.gradle.kts` が `modules/<モジュール名>` に対応づける。ADR-168）（例: `analysis-code-gen-processor-api`、パスは `:analysis-code-gen-processor-api`）
- 公開しない検査用・テスト用のモジュール（`e2e-tests`・`engine-tests`・`differential`・`pbt`・`quality`・`test-foundation`・`ksp-compatibility-tests`・`benchmarks`・`architecture-test`・`test-processors:*`・`real-world-ports:*`）は短い名前のまま。ディレクトリは `test/` の下に、さらに短い名前で置く（`:e2e-tests` → `test/e2e/`。ADR-168）
- 内部専用のモジュールを足すときは `settings.gradle.kts` の `internalOnlyModules` と `testModuleDirs`（Gradle 名 → `test/` の下の場所）に足す。足さないと設定時に失敗する
- パッケージは group と同じ根の `me.tbsten.analysis.code.gen.<短い名前>`（`analysis-code-gen-processor-api` → `processorapi`。ADR-044）
