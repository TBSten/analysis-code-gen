# テストケースの候補置き場

実装の途中で気づいたテストケースを溜めておく場所。ここにある候補はケース総数にも通過数にも数えない。
取り込みはマイルストーン達成時と振り返りのときだけ。ルールは [pm/14-pm-plan.md「途中で気づいたテストケースの溜め方」](../pm/14-pm-plan.md) を参照。

| 仮 ID | 内容 | 種類 | 見つけた日 / スレッド | きっかけ | 入れたいマイルストーン | 振り分け |
|---|---|---|---|---|---|---|
| CB-1 | Room 3（`androidx.room3:room3-compiler` 3.0.x、KSP 専用・JS / Wasm 対応）を Bridge で動かし、K と一致する | E / D | 2026-11-26 / ACG-36 | Room 2.x が保守のみになり、Room 3 を使う実プロジェクト（joreilly/BikeShare）が出てきた（ADR-019） | M3 達成後 | 未 |
| CB-2 | kotlin-inject・dagger・room の専用パターンをカタログに足す（オプション値が効く入力。いまは背景コードで値を渡すだけ） | D | 2026-12-07 / XD-11 を通る配線にする | XD-07 のオプション値が、専用パターンの無い 3 つでは効く入力を持たない（ADR-158） | M3 達成後 | 取り込み済み（ADR-162）: ケースは増やさず XD-04・XD-07 の入力を深くした。kotlin-inject・dagger・room の専用パターン KIN・DAG・ROM-O-000n |
| CB-3 | 複数 SourceSet（expect/actual を commonMain・iosMain・jvmMain に置く）と Android（androidMain）の背景コードを、Gradle フィクスチャのランナーで K と B で実際にビルドして比べる | D / E | 2026-12-07 / XD-11 を通る配線にする | CMN-O-0001・0009 は同じプロセス内の K・B（SourceSet 1 つ）ではビルドが通らず、同じ失敗を比べるだけになっている（ADR-158） | M3 達成後 | 取り込み済み（ADR-162）: ケースは増やさず XD-04・XD-07 が Gradle のビルドで K と B を比べる。Android は SDK のある環境（CI）だけ |
