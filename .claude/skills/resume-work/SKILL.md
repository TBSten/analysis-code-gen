---
name: resume-work
description: 止まった作業を続きから再開する手順。スレッドやセッションを新しく始めたとき、クールタイム明け、「続きから」「再開して」と言われたときに使う。
---

# 作業を再開する

ルールの正は `.claude/rules/resume-and-handoff.md`。この順で現在地を拾う。

1. **担当の作業を特定する**: スレッド名・指示に書かれた作業と、その PR（無ければ branch）。PR 本文の `## 次の一手`・`## 保留` 節とスレッドの直近のやり取りを読む（Notion のチケットは使わない。ADR-120）
2. **成果の現在地を見る**
   ```bash
   git fetch origin
   git log --oneline origin/main -10
   git branch -r | grep claude/          # 同じ作業の WIP branch が残っていないか
   gh api 'repos/TBSten/analysis-code-gen/pulls?state=open&per_page=100' --jq '.[] | [.number,.head.ref,.title] | @tsv'
   ```
   関係する PR があれば状態（open / merged / CI）を確かめる
3. **テストケースの通過状況を見る**: `test/quality/test-cases.csv`（または共有フォルダ `test/quality/`）と main の CI。担当ケース ID のうち保留のものが残りの仕事
4. **ADR を読む**: PR 本文・スレッドにある ADR と、`pm/28-adr.md` の索引で関係しそうなもの
5. **着手する**: PR（無ければ draft PR）の `## 次の一手` に「これから何をするか」を 1 行書いてから手を動かす

## 迷ったとき

- 次の一手が曖昧・古い: 2〜4 の結果から自分で決め、PR 本文に書き直してから進める
- 他スレッドの作業と重なりそう: `pm/p1-plan.md` の波と担当を見て、依存先の PR・スレッドの状態を確かめる
