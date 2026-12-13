# CI と定期実行

決定の理由は ADR-026（共有フォルダ `pm/adr/ADR-026-ci-and-schedules.md`）。ここには「何がいつ回るか」と、人が GitHub で設定することだけを書く。

## 何がいつ回るか

| ワークフロー | いつ | 中身 | 知らせ方 |
|---|---|---|---|
| `ci.yml` | PR・main への push | 軽い検査（script。doc-lint を含む）、`./gradlew build`（e2e-tests のテストを除く）と、e2e-tests のテストを 3 分割した job `e2e`（`-Pacg.testShard=i/3`、ADR-106）を Kotlin 2 版で、`rw-incremental`（`slow` ケース、ADR-092） | PR のチェック。必須は `ci-ok` だけ |
| `nightly.yml` | 毎日 04:00 JST | 全 Kotlin 版の build、macOS、保留中ケースの実行（4 分割・1 件 5 分まで、ADR-057） | issue `nightly-failure` / `unexpected-pass` |
| `bench.yml` | 毎日 06:30 JST | 性能・メモリのベンチ（種別 B。PERF・MEM-03・RW-ALL-P1）。KSP2 以下の判定と、前回比 10% の退行検出（ADR-084） | issue `bench-regression` |
| `kotlin-upstream.yml` | 毎日 08:00 JST | Maven Central の Kotlin と `gradle/kotlin-versions.txt` の差 | issue `kotlin-upstream` |
| `docs.yml` | docs などの PR・main への push | サイトのビルド、Dokka、内部リンク検査、Pages へのデプロイ | PR のチェック |
| `pbt-hourly.yml` | 毎時 | PBT × E2E（ACG-40 が追加。詳細は ADR-022）。job `pbt`（`:pbt:test`）と job `xd`（三者差分 XD の網羅層・ランダム層と、一巡後の XD-11。ADR-126）は並列。`pbt` は 1 回 30 分前後・上限 40 分・24 分割、`xd` は 1 回に同じ版の 2 区画を回して 40 分前後・上限 45 分（ADR-158）。XD-11 は、全版 × 全区画の記録がそろい、見るラベルに足りないものが無いときだけ流す（足りないラベルを出す区画は補助テスト `XdCoverageNeedsTest` が `xd11-needs.json` に書き、次の回が先に回す。ADR-176） | ACG-40 の取り決め |
| `lic-01.yml` ほか | PR・push | 出所記録・版一覧・Processor 一覧の検査（ci-ok の外。必要なら必須に足す） | PR のチェック |

定期実行（毎時 PBT・Nightly・kspt・fixtures・Kotlin upstream）が終わるたびに、`run-history.yml` が `progress-data` branch の `history/runs.jsonl` に 1 行追記する（cancelled も含む。ADR-058）。数値は `python3 scripts/ci/run_history.py summary --history runs.jsonl --hours 24` で期待回数と比べて見る。

CI・Nightly・毎時 PBT の main での実行結果は `progress-data.yml`（ACG-30、ADR-032）が集めて `progress-data` branch に push する。ワークフローの `name:` を変えるときは `progress-data.yml` の `workflows:` も合わせる。

ticker（`pbt-hourly-ticker.yml`）が GITHUB_TOKEN で dispatch した毎時 PBT は、終わっても `workflow_run` を起こさない（GitHub の仕様）。そのため `pbt-hourly.yml` の最後の job `record` が、結果を入れて `progress-data.yml` を dispatch して積む（ADR-154）。同じ実行を `workflow_run` も積もうとしたら、積み済みなので飛ばす。取りこぼした実行は `gh api -X POST repos/<repo>/actions/workflows/progress-data.yml/dispatches -f ref=main -f 'inputs[run_id]=…' -f 'inputs[kind]=pbt' -f 'inputs[sha]=…' -f 'inputs[event]=…' -f 'inputs[conclusion]=success' -f 'inputs[finished_at]=…'` で手で積める。

issue は同じラベルで 1 つだけ開き、続けて落ちたらコメントを足す。回復したら自動で閉じる。毎朝 09:00 の振り返りはこの issue を見る。

## テストに渡す値

`-P` で渡すと、テスト JVM に同じ名前の system property で届く（`build-logic/src/main/kotlin/acg.jvm.gradle.kts`）。

| property | 既定 | 意味 |
|---|---|---|
| `acg.kotlin` | 一覧の最新 stable | テスト対象の Kotlin 版。CI の matrix がこれを切り替える |
| `acg.bench` | `false` | `true` でベンチ（種別 B）だけを流す。既定ではベンチは流さない（共有ランナーで揺れるため。`bench.yml` が使う。ADR-084） |
| `acg.slow` | `false` | `true` で `case(slow = true)` のケース（今は RW-ALL-I1）だけを流す。既定では流さない（`build` の timeout を超えるため。`ci.yml` の `rw-incremental` job が使う。ADR-092） |
| `acg.hourly` | `false` | `true` で `case(hourly = true)` のケース（今は XD-11）だけを流す。既定では流さない（毎時の job が持ち回る `.pbt-state/coverage`（正は branch `pbt-coverage`、ADR-141）が前提のため。`pbt-hourly.yml` の job `xd` が使う。ADR-126） |
| `acg.mavenMirror` | なし | Maven Central のミラー。あれば `e2e-tests` が TestKit の Gradle home に `gradle/init/acg-maven-mirror.init.gradle` を置き、included build まで含む全ビルドでミラーを先に見る（429 対策。ADR-118・121）。CI の `e2e`・`rw-incremental` が渡す。外側の Gradle には、`./gradlew` を流す job が `~/.gradle/init.d` に同じ init script を置き、環境変数 `ACG_MAVEN_MIRROR` を渡す（置き忘れは `scripts/ci/check_workflow_mirror.py` が PR で落とす。ADR-136） |
| `acg.testShard` | なし | `i/n` でテストクラスを n 分割し i 番目だけ流す（e2e-tests の並列化。重みはケース数、ADR-106）。job の要約に遅いクラスが出るので、偏ったら見直す |
| `acg.runPending` | `false` | `true` で保留中のケースも実行し、通ったら `build/acg/unexpected-pass/*.txt` に `ID<TAB>テスト名` を書く（ACG-37） |

## テストを弱める変更の検出

2 つで分担する。

- `scripts/ci/test_guard.py`（`checks` job）: PR で追加したテストの行に、PendingCase 以外の無効化（`@Ignore` / `@Ignored`、`enabled = false`、`xtest` / `xcase`、`"!名前"`、assume 系）があれば落とす
- `:quality:checkCaseIds`（ACG-37、`build` に含む）: `test/quality/case-status.csv` を比較元（PR は最新の main、main への push は push 前の main。ADR-045）と比べ、有効だったケースの保留への逆戻りと消失を落とす。例外は ADR 付きで `test/quality/case-exceptions.csv`

## 検査を足すとき

script で済む検査は `ci.yml` の `checks` job に step を足す。Gradle のタスクなら `build` に依存させれば matrix の両方で回る。必須チェックは `ci-ok` が全 job をまとめるので、保護設定は変えなくてよい。

## 人が GitHub で設定すること

Agent の環境からはリポジトリ設定を変えられないため、てべすてん が一度だけ行う。

1. **ブランチ保護**: Settings → Branches（または Rules → Rulesets）で `main` に「Require status checks to pass」を付け、`ci-ok` を必須にする。「Require branches to be up to date」は任意。bot が push する `progress-data` branch は保護の対象外にする（`main` だけを対象にすれば足りる）
2. **GitHub Pages**: Settings → Pages → Build and deployment の Source を「GitHub Actions」にする。有効になるまで `docs.yml` はデプロイを飛ばして警告だけ出す
3. **Actions の権限**: Settings → Actions → General → Workflow permissions は既定（read）のままでよい。issue を書く job は自分で `issues: write` を宣言している

## schedule が動かないとき（ACG-53）

2026-11 時点では GitHub の schedule が不安定なため、Claude の定期タスク「定期実行の代わりの起動」（毎時 :40 JST、03〜08 時を除く）が足りない実行を `workflow_dispatch` で起こしている（ADR-059）。毎時 PBT は直近 60 分に実行が無ければ、Nightly・kspt は 02 時台、fixtures は月曜 02 時台、Kotlin upstream は 09 時台に起こす。schedule が遅れて後から起きた実行は、最初の `gate` job（`scripts/ci/schedule_gate.py`）が中身を飛ばす。schedule が 3 日続けて期待回数どおりに動いたら（`run_history.py summary` で確かめる）、定期タスクを止めてよい。

**毎時 PBT だけは ticker が回す（ADR-152）**: 定期タスクは JST 03〜08 時に止まるので、毎時 PBT の 24 時間の回数（進捗レポートの基準は 20 回以上）が足りなくなった。`pbt-hourly-ticker.yml` の job が 5 時間生きて毎時 :30 UTC に `pbt-hourly.yml` を dispatch し、終わるとき次の ticker を dispatch する（連鎖）。直近 45 分に実行があれば飛ばすので、schedule・定期タスクと 2 度流さない。連鎖が切れたら毎時 :50 の schedule か `gh workflow run pbt-hourly-ticker.yml` で再開する。

**毎日の Bench も同じ ticker が起こす（ADR-184）**: bench.yml の schedule（06:30 JST）は 5〜15 時間遅れる日が続くので、ticker が UTC 21〜23 時台の :30 に、直近 20 時間に全件の実行（絞り込み・保留なしを除く）が無ければ `bench.yml` を dispatch する。遅れて起きた schedule は gate が飛ばす。

1. `gh api 'repos/tbsten/analysis-code-gen/actions/runs?event=schedule' --jq .total_count` で schedule の run を数える
2. 0 件なら、まず `workflow_dispatch` で手動起動して中身が動くか確かめる
3. 中身が動くのに schedule だけ起きないときは、GitHub 側の schedule 登録の問題。Actions 画面で対象のワークフローを Disable → Enable するか、cron のあるファイルを触る PR を main に入れて登録し直す
4. それでも起きないときは てべすてん に Settings → Actions → General の確認を頼む
