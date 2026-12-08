# scripts/progress — 進捗レポートのコマンド

進捗レポート（`pm/progress-report-format.md`）の機械的な部分 `auto.json` を作る。決めた理由は ADR-032。

## 流れ

1. main の CI・夜間・定期ベンチ・毎時 PBT が終わると、`.github/workflows/progress-data.yml` が JUnit XML を `collect` でケースごとの結果にまとめ、`progress-data` branch の `runs/<ci|nightly|bench|pbt>/` に積む
2. 2 時間ごとの定期実行が、main を checkout した場所で `report` を呼んで `auto.json` を書く
3. サポート Agent が `notes.json` を書き、進捗 Artifact は 2 つの JSON だけを読んで描く

## 定期実行で打つコマンド

```bash
git fetch origin main progress-data && git checkout --detach origin/main
python3 scripts/progress/progress_report.py report \
  --prev /mnt/project-files/pm/progress/auto.json \
  --out  /mnt/project-files/pm/progress/auto.json \
  --threads /tmp/threads.json        # 任意。無ければ前回の値を引き継ぐ
```

`--threads` は `[{"name":"スレッド名","hours":2.1}]`（使うのは `hours` の合計だけ。進捗履歴の「稼働時間の累計」に出す。チケットごとの節は 2026-12-01 に廃止、ADR-120）、`--bench` は `{"ratios":{"PERF-01":0.8}}`（KSP2 比。無ければ Bench の実行記録から自動で出す。下の「性能の点」）。

## 数え方（要点）

| 状態 | 条件 |
|---|---|
| passing | `case-status.csv` で enabled、かつ main の直近 3 回の CI すべてで pass。CI が skip し続けるケース（種別 B・OS 別）だけは、そのケースを走らせた Bench・Nightly の直近 3 回すべてで pass、かつ最新が 3 日以内（ADR-123） |
| unconfirmed | fail は無いが 3 回の pass がそろっていない（有効にした直後・まだ走っていない）。通過に数えない |
| flaky | pass と fail が混ざる。通過に数えない |
| failing | 直近 3 回に fail があり pass が無い |
| pending / missing | `case-status.csv` のまま |

- **取得失敗の回は窓に数えない（ADR-149）**: fixture のビルドが、リモートのリポジトリから依存・プラグインを取れずに落ちた失敗（`Could not find … Searched in the following locations: - https://…`、429・タイムアウトなど。`INFRA_FAILURE_PATTERNS`）は、`collect` が `fail` でなく `infra`（ケースが実行されなかった）にし、`report` はその回が無かったものとして前の回を窓に入れる。実行して負けた回（比・ヒープ・生成物の assert）は今までどおり fail。文面で見分けられなかった記録や、キャッシュから前回の結果が戻っただけの記録は `infra-runs.json`（runId と finishedAt。`cases` で ID も指定できる）で直す。定期実行・診断の流しは `acg.tests` がビルドキャッシュを使わない。progress-data は手で直さない
- 任意（M 列が `任意`）のケースは合格ラインの外なので数えない。ベンチマーク（種別 B）は正しさに数えない
- 成果物とケースの対応は `progress_report.py` の `DELIVERABLES`。一覧に区分が増えたらそこに足す（自己テストが漏れを落とす）
- `next`（次回の見込み）は実行時刻 + 2 時間。03:00〜09:00 に入るときは 09 時の同じ分にずらす
- `prevDeliverables`（前回の成果物ごとの `c` / `p`）を `auto.json` に持たせる。進捗 Artifact が品質レベルのバーに薄く重ねて、前回との差を見せる。マイルストーンの予定や算出式には触れない
- `prevMilestones`（前回のマイルストーンごとの `passed` / `total`）も持たせる。進捗 Artifact が通過数の右に前回との差分を出す。予定の値は持たない
- 成果物ごとに `detail`（点数の元の値）も持たせる。`correct` は M1/M2/M3 の通過数・状態別の件数・上限の理由、`perf` はベンチマークの件数・KSP2 比・0 点の理由。進捗 Artifact が各行を開いたときに出す。算出式（`correctness()` / `performance()`）は変えない
- `designCoverage`（設計書の章ごとの通過数 `areas` と、合格ラインの外の任意ケース `outsideDenominator`）も持たせる。対応は `DESIGN_AREAS`（成果物とは別の切り方で、点数・合格ラインには関わらない。自己テストが漏れを落とす）。進捗 Artifact が「設計書の章ごとの達成」に出す（てべすてん、2026-12-07）
- 数字がおかしいときは `auto.json` を手で直さず、このコマンドを直す
- **マイルストーンの予定（グラフの薄い帯）は人の指示なしに変えない**（てべすてん、2026-11-26）。`milestones` の `start` / `guide` / `p50` / `p80`、`phases` の `start` / `end`、`goOffset`、`projectStart` が対象。コマンドは前回の値を引き継ぐだけで、Agent も `--prev` に渡す前に書き換えない。変えたいときは notes.json の `scheduleProposals` に相談を書く（`{"target":"P1","field":"start","from":4,"to":2.05,"reason":"…","since":"11/26 03:30","ifNot":"…"}`、数値で書けないときは field/from/to の代わりに `change`。詳細は `pm/progress-report-format.md`）。マイルストーンの下に相談として出るので、てべすてん が認めたら `--prev` の値を直す

## 品質レベルは正しさ・性能・網羅の 3 軸（ADR-166）

| 軸 | 満点 | 出し方 |
|---|---|---|
| 正しさ | 10 | `correctness()`。M1 100% で 3.0・M2 100% で 5.0・M3 90% で 8.0・100% で 9.0・定期 PBT 24h 緑で 10.0。**前の段が未達でも次の段は通過率を掛けて入る**（崖なし）。種別 B は数えない |
| 性能 | 10（対象外の成果物は無し） | `PERF_SCOPE` の成果物ごとの比のケースの KSP2 比と、測定ケース（種別 B）の通過割合 × 10 の小さいほう。比のケースが無い成果物は 8.0 止まり。flaky・失敗・保留の測定ケースが満点に混ざらない |
| 網羅 | 10 | 機能の達成度（`test/quality/design-features.csv`）と、カタログの K 確認済みの必須の値（`CATALOG_SCOPE`）の平均 |

- `detail.correct` は種別 B を除いた件数（states と合う）、`detail.measured` が種別 B。`detail.*.notPassing` に通っていないケースの ID が出る
- `designCoverage.features` が機能別の達成表（達成度・通過 / 定義 / 望ましい数・穴）。`flakyRates` は flaky のケースの直近 10 回の通過回数
- 機能マップの書き方: `cases` は空白区切りの ID（`KSPT-*` で前方一致）、`tiers` は `e`（U/I/E）`p`（P）`d`（D）`r`（RW-*）`b`（B）を `+` でつなぐ。ケースが無い観点も行を足して穴として見せる。`want_cases` を下げるときは ADR が要る
- 自己テストが、機能マップのケース ID・成果物・`PERF_SCOPE` が一覧と合っているかを見る

## 性能の点（ADR-128）

- `collect` が Bench の `results.tsv` から KSP2 比（baseline が `Ksp2` / `K` の行。PERF-09 は外す）を実行記録の `bench` に残し、`report` が `--bench` 無しでそこから `ratios` を作る
- 数えるのは `BENCH_KSP2_CASES`（PERF-01〜08・RW-ALL-P1）。ケースごとの比 = 直近 3 回の実行の中央値（1 回の実行で行が複数あるときは最も遅い行）。3 日より古い・まだ測れていないケースは 1.0（速くない）
- 毎日の Bench は保留の B ケースも流す（PERF-01・07 の比を残すため）

## 自己テスト

```bash
python3 scripts/progress/test_progress_report.py
```
