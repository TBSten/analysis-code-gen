#!/usr/bin/env python3
"""進捗レポートの機械的な部分（auto.json）を作るコマンド（ACG-30、ADR-032）。

サブコマンド:
  collect  JUnit XML（CI の test-results）からケースごとの結果を集め、1 回分の実行記録 JSON を書く。
           CI（.github/workflows/progress-data.yml）が main の実行ごとに呼び、progress-data branch に積む
  report   テストケース一覧・ケースの状態・実行記録を集計し、auto.json を書く。定期実行（2 時間ごと）が呼ぶ

使い方（定期実行。リポジトリの main を checkout した場所で）:
  git fetch origin progress-data
  python3 scripts/progress/progress_report.py report \\
      --prev /mnt/project-files/pm/progress/auto.json \\
      --out  /mnt/project-files/pm/progress/auto.json \\
      [--threads threads.json] [--bench bench.json]

数字はこのコマンドだけが出す。おかしいと思ったら auto.json を手で直さず、このコマンドを直す。
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import io
import json
import re
import statistics
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

JST = dt.timezone(dt.timedelta(hours=9))
REPO = Path(__file__).resolve().parents[2]

# テスト名は "[ID] タイトル"（ADR-030）。ID の書式は CaseDeclaration.ID_PATTERN と同じ
CASE_NAME = re.compile(r"\[([A-Z]+(?:-[A-Z]+)*-[A-Z0-9]+[a-z]?|KSPT-[A-Za-z0-9_]+)\]")

# 「直近 3 回の CI がすべて成功したものだけを通過とする」（pm/progress-report-format.md）
PASS_WINDOW = 3
# CI の build・e2e では走らせないケース（種別 B・OS 別）は、走らせる定期実行（Bench・Nightly）の直近 PASS_WINDOW 回で数える（ADR-123）。
# 最新の実行がこの時間より古いと、今も通るかは分からないので数えない
AUX_WORKFLOWS = ("bench", "nightly")
# 毎時の定期実行（PBT hourly）だけが流すケース（`hourly = true`、XD-11。ADR-126）も、CI は skip し続ける。AUX と同じ規則で、
# 毎時の実行の直近 PASS_WINDOW 回（そのケースを流した実行だけ）で数える（ADR-158）。表示用の auxRuns は Bench・Nightly のままにする
HOURLY_WORKFLOWS = ("pbt",)
AUX_MAX_AGE = dt.timedelta(days=3)
# 定期 PBT が「24 時間続けて成功」とみなす最低回数（1 時間ごと。取りこぼしを 4 回まで許す）
PBT_MIN_RUNS_24H = 20
ENABLED = ("passing", "unconfirmed", "flaky", "failing")
# 進捗履歴に残す点の数（2 時間ごと × 約 3 日）
HISTORY_KEEP = 36

# 成果物 → ケース ID の対応（ADR-032）。上から順に最初に当たったものに入れる。
# 一覧にケースの区分が増えたら、ここに足す（自己テストが「どこにも入らないケース」を落とす）
DELIVERABLES: list[tuple[str, list[str]]] = [
    ("Processor 向け API", [r"API", r"DEF", r"LIF", r"HYB"]),
    ("解析・コード生成エンジン", [r"ANA", r"INC", r"RND", r"CCH", r"MOD", r"OUT", r"FAIL", r"TRM", r"DET", r"MEM", r"PERF"]),
    ("Gradle plugin", [r"GRD", r"KMP", r"GCC", r"CLI", r"VER"]),
    ("KSP Bridge", [r"BRG", r"BINC", r"BKMP", r"BIN", r"MIX", r"LIC", r"KSPT-[A-Za-z0-9_]+"]),
    ("既存 Processor 移植 (Bridge)", [r"RW-[A-Z]+-B\d+", r"RW-CMB-0[13]", r"RW-ALL-[A-Z]\d+"]),
    ("既存 Processor 移植 (Rewrite)", [r"RW-[A-Z]+-N\d+", r"RW-CMB-02"]),
    ("E2E テストフレームワーク", [r"TST", r"PBT", r"XD"]),
    ("ドキュメントサイト", [r"DOC"]),
]


# 設計書の章 → ケース ID の対応。「設計のどこまでが通ったか」を見せる表示用で、点数・合格ラインには関わらない。
# 成果物（DELIVERABLES）とは別の切り方（章ごと）。一覧にケースの区分が増えたら、ここにも足す（自己テストが漏れを落とす）
DESIGN_AREAS: list[tuple[str, str, list[str]]] = [
    ("7.2", "Native Processor API と AA 解析", [r"API", r"ANA"]),
    ("6・7.3", "Gradle DSL・KGP / AGP 統合・CLI", [r"GRD", r"GCC", r"CLI"]),
    ("5", "KMP（SourceSet First）", [r"KMP", r"BKMP"]),
    ("8", "解析環境の維持・無効化・メモリ", [r"CCH", r"MOD", r"MEM"]),
    ("9", "マルチラウンド・Deferred・停止", [r"RND", r"DEF", r"LIF", r"TRM", r"DET"]),
    ("10", "増分処理・不要な生成物の削除・回復", [r"INC", r"OUT", r"FAIL"]),
    ("11", "KSP Bridge・Hybrid・互換", [r"BRG", r"BINC", r"BIN", r"MIX", r"HYB", r"LIC", r"KSPT-[A-Za-z0-9_]+"]),
    ("13", "性能", [r"PERF"]),
    ("14", "Kotlin / AA のバージョン互換", [r"VER"]),
    ("15", "テスト基盤・PBT・三者差分", [r"TST", r"PBT", r"XD"]),
    ("15.3", "実用 Processor の E2E", [r"RW-[A-Z]+-[A-Z]*\d+"]),
    ("-", "ドキュメントサイト", [r"DOC"]),
]


def _match(patterns: list[str], case_id: str) -> bool:
    for p in patterns:
        # 区分だけの書き方（"API"）は "API-数字…" に当てる
        rx = p if "-" in p or "\\" in p else p + r"-[A-Z0-9]+[a-z]?"
        if re.fullmatch(rx, case_id):
            return True
    return False


def deliverable_of(case_id: str) -> str | None:
    for name, patterns in DELIVERABLES:
        if _match(patterns, case_id):
            return name
    return None


def design_area_of(case_id: str) -> str | None:
    for chapter, _, patterns in DESIGN_AREAS:
        if _match(patterns, case_id):
            return chapter
    return None


# ---------------------------------------------------------------- collect


# 「ケースが実行されなかった」ことを示す失敗の文面（ADR-149）。fixture のビルドが、リモートのリポジトリから
# 依存・プラグインを取れずに落ちたもの。ケース自身の期待（KSP2 比・ヒープ・生成物）を確かめる前に落ちているので、
# 性能や正しさで「負けた」とは数えない。文面は狭く取る（リモートの URL を探して無かった・ネットワークの失敗だけ）。
# ローカルのリポジトリ（file:）で見つからない、assert の失敗、生成物が空などは、本物の失敗なので含めない
INFRA_FAILURE_PATTERNS = [
    # 「Could not find X. Searched in the following locations: - https://…」（Plugin Portal・Maven Central が一時的に無いと返した）
    re.compile(r"Could not find \S+\.\s+Searched in the following locations:\s*- https?://"),
    re.compile(r"Could not (?:GET|HEAD) '?https?://"),
    re.compile(r"Received status code (?:429|5\d\d) from server"),
    re.compile(r"(?:Read|Connect) timed out"),
    re.compile(r"Connection reset|UnknownHostException|Remote host terminated the handshake"),
]


def is_infra_failure(tc: ET.Element) -> bool:
    """失敗した testcase の文面が、リモートの取得失敗（INFRA_FAILURE_PATTERNS）か。"""
    for el in list(tc.findall("failure")) + list(tc.findall("error")):
        text = (el.get("message") or "") + "\n" + (el.text or "")
        if any(p.search(text) for p in INFRA_FAILURE_PATTERNS):
            return True
    return False


def collect_junit(dirs: list[Path]) -> dict[str, str]:
    """JUnit XML を読み、ケース ID → pass / fail / infra / skip を返す。

    1 回の実行の中に同じケースが何度出ても（Kotlin の matrix・1 ケース複数テスト）、
    1 つでも失敗なら fail、失敗が無く 1 つでも通れば pass、全部 skip なら skip。
    infra は「実行されなかった」失敗（リモートの取得失敗。INFRA_FAILURE_PATTERNS）。本物の失敗（fail）があれば fail が勝ち、
    infra と pass が混ざれば infra（全部は確かめられていない）。
    """
    result: dict[str, str] = {}
    rank = {"skip": 0, "pass": 1, "infra": 2, "fail": 3}
    for d in dirs:
        for f in sorted(d.rglob("*.xml")) if d.exists() else []:
            try:
                root = ET.parse(f).getroot()
            except ET.ParseError:
                continue
            for tc in root.iter("testcase"):
                m = CASE_NAME.search(tc.get("name", ""))
                if not m:
                    continue
                if tc.find("failure") is not None or tc.find("error") is not None:
                    st = "infra" if is_infra_failure(tc) else "fail"
                elif tc.find("skipped") is not None:
                    st = "skip"
                else:
                    st = "pass"
                cid = m.group(1)
                if cid not in result or rank[st] > rank[result[cid]]:
                    result[cid] = st
    return dict(sorted(result.items()))


# 性能の「KSP2 比」に数える行は、比べる基準（baseline 列の最後の区切りの後ろ）が KSP2 のもの。
# PERF-09 のように Native と Bridge を比べる行は KSP2 比ではないので数えない（ADR-128）
KSP2_BASELINES = ("Ksp2", "K")
# 成果物の「性能」に数えるケース。Bench に載ったことがあるかどうかではなく、一覧の側で決める（測れていないケースを数えないで済ませない）
BENCH_KSP2_CASES = ("PERF-01", "PERF-02", "PERF-03", "PERF-04", "PERF-05", "PERF-06", "PERF-07", "PERF-08", "RW-ALL-P1")
# ケースごとの比は、その比を載せた直近の実行この回数の中央値にする（1 回ぶれても点が揺れない。CI の 3 回の規則と揃える）
BENCH_WINDOW = 3


def collect_bench(dirs: list[Path]) -> dict[str, list[float]]:
    """`results.tsv`（bench の比）を読み、ケース ID → KSP2 比の行（複数あり得る）を返す。KSP2 比でない行は捨てる。"""
    rows: dict[str, list[float]] = {}
    for d in dirs:
        for f in sorted(d.rglob("results.tsv")) if d.exists() else []:
            with f.open(newline="", encoding="utf-8") as fh:
                for row in csv.DictReader(fh, delimiter="\t"):
                    try:
                        ratio = float(row["ratio"])
                    except (KeyError, TypeError, ValueError):
                        continue
                    if row.get("baseline", "").rsplit("/", 1)[-1] in KSP2_BASELINES:
                        rows.setdefault(row["case"], []).append(ratio)
    return dict(sorted(rows.items()))


def bench_ratios(runs: list[dict], now: dt.datetime) -> dict[str, float]:
    """実行記録から、ケース → KSP2 比（その実行の最も遅い行。複数の行の全部が 1.0 以下でその実行は 1.0 以下）。

    1 ケースの比は、そのケースの比を載せた直近 BENCH_WINDOW 回の実行の中央値。最新が AUX_MAX_AGE より古いときと、
    まだ一度も測れていないケースは「速くない」扱い（1.0）にする。測れていないことを速いことにしない（ADR-128）。
    """
    by_case: dict[str, list[tuple[str, float]]] = {}
    for r in runs:
        for cid, xs in (r.get("bench") or {}).items():
            by_case.setdefault(cid, []).append((r["finishedAt"], max(xs)))
    out: dict[str, float] = {}
    for cid in BENCH_KSP2_CASES:
        seen = sorted(by_case.get(cid, []))[-BENCH_WINDOW:]
        if not seen or now - parse_time(seen[-1][0]) > AUX_MAX_AGE:
            out[cid] = 1.0
        else:
            out[cid] = round(statistics.median(v for _, v in seen), 4)
    return out


def cmd_collect(a: argparse.Namespace) -> int:
    cases = collect_junit([Path(p) for p in a.results])
    bench = collect_bench([Path(p) for p in a.results])
    record = {
        "workflow": a.workflow,
        "runId": a.run_id,
        "sha": a.sha,
        "event": a.event,
        "conclusion": a.conclusion,
        "finishedAt": a.finished_at,
        "cases": cases,
        **({"bench": bench} if bench else {}),
    }
    Path(a.out).parent.mkdir(parents=True, exist_ok=True)
    Path(a.out).write_text(json.dumps(record, ensure_ascii=False, indent=0) + "\n", encoding="utf-8")
    counts = {k: sum(1 for v in cases.values() if v == k) for k in ("pass", "fail", "infra", "skip")}
    print(f"{a.out}: ケース {len(cases)} 件（{counts}）")
    return 0


# ---------------------------------------------------------------- report: 入力


@dataclass
class Case:
    id: str
    milestone: str  # M1 / M2 / M3 / 任意
    kind: str  # U / I / E / D / P / B
    status: str  # enabled / pending / missing（case-status.csv）


def read_cases(inventory: Path, status: Path) -> list[Case]:
    st = {r["id"]: r for r in csv.DictReader(io.StringIO(status.read_text(encoding="utf-8")))}
    out = []
    for r in csv.DictReader(io.StringIO(inventory.read_text(encoding="utf-8"))):
        m = re.search(r"M[123]", r["milestone"])
        out.append(Case(r["id"], m.group(0) if m else "任意", r["kind"].strip()[:1], st.get(r["id"], {}).get("status", "missing")))
    return out


def load_runs_from_dir(d: Path) -> list[dict]:
    return [json.loads(f.read_text(encoding="utf-8")) for f in sorted(d.rglob("*.json"))] if d.exists() else []


def load_runs_from_ref(ref: str, repo: Path) -> list[dict]:
    """progress-data branch（ref）の runs/ 以下の JSON を checkout せずに読む。"""
    ls = subprocess.run(["git", "-C", str(repo), "ls-tree", "-r", "--name-only", ref, "--", "runs"], capture_output=True, text=True)
    if ls.returncode != 0:
        print(f"警告: {ref} を読めない（git fetch origin progress-data を先に実行）。CI の結果なしで集計する", file=sys.stderr)
        return []
    runs = []
    for name in ls.stdout.split():
        if name.endswith(".json"):
            blob = subprocess.run(["git", "-C", str(repo), "show", f"{ref}:{name}"], capture_output=True, text=True, check=True)
            runs.append(json.loads(blob.stdout))
    return runs


INFRA_OVERRIDES = Path(__file__).with_name("infra-runs.json")


def apply_infra_overrides(runs: list[dict], overrides: list[dict]) -> list[dict]:
    """収集の時点で文面から見分けられなかった「実行されなかった回」を、記録（runId と finishedAt）で指定して直す（ADR-149）。

    指定した記録の fail をすべて infra にする（pass・skip はそのまま）。`cases` に ID を並べたときは、その ID だけ
    pass・fail のどちらも infra にする（ビルドキャッシュから前回の結果が戻っただけで、流していない pass など）。
    progress-data は手で直さないので、直しはここに残す。
    """
    by_key = {(str(o["runId"]), o["finishedAt"]): o.get("cases") for o in overrides}
    out = []
    for r in runs:
        key = (str(r.get("runId")), r.get("finishedAt"))
        if key in by_key:
            ids = by_key[key]
            r = {**r, "cases": {k: ("infra" if (v in ("pass", "fail") if ids and k in ids else v == "fail" and not ids) else v)
                                for k, v in r["cases"].items()}}
        out.append(r)
    return out


def parse_time(s: str) -> dt.datetime:
    return dt.datetime.fromisoformat(s.replace("Z", "+00:00"))


# ---------------------------------------------------------------- report: 集計


def case_states(cases: list[Case], ci_runs: list[dict], aux_runs: list[dict] | None = None, now: dt.datetime | None = None) -> dict[str, str]:
    """ケース → passing / unconfirmed / flaky / failing / pending / missing。

    passing は「有効」かつ直近 PASS_WINDOW 回の main の CI すべてで pass。
    pass と fail が混ざれば flaky、fail だけなら failing。fail が無いのに 3 回そろわない（有効にした
    直後で、まだ CI で走っていない・前の実行にそのケースが無い）なら unconfirmed。passing 以外は通過に数えない。

    CI がそのケースを skip し続けている（種別 B・OS 別。CI では走らせない作り）ときだけ、
    走らせる定期実行 aux_runs（Bench・Nightly・毎時の PBT）の直近 PASS_WINDOW 回（そのケースを走らせた実行だけ）で同じ規則を当てる。
    最新の実行が AUX_MAX_AGE より古いときは unconfirmed（ADR-123）。

    リモートの取得失敗でケースが実行されなかった回（"infra"。ADR-149）は、窓に数えない（pass にも fail にもせず、
    その回が無かったものとして、さらに前の回を窓に入れる）。基準は緩めない: 実行して負けた回（fail）は今までどおり数える。
    """
    ci_sorted = sorted(ci_runs, key=lambda r: r["finishedAt"])
    aux = sorted(aux_runs or [], key=lambda r: r["finishedAt"])
    out = {}
    for c in cases:
        if c.status != "enabled":
            out[c.id] = c.status
            continue
        recent = [r for r in ci_sorted if r["cases"].get(c.id) != "infra"][-PASS_WINDOW:]
        res = [r["cases"].get(c.id) for r in recent]
        skipped_by_ci = "skip" in res and not any(x in ("pass", "fail") for x in res)
        if skipped_by_ci:
            ran = [r for r in aux if r["cases"].get(c.id) in ("pass", "fail")][-PASS_WINDOW:]
            res = [r["cases"][c.id] for r in ran]
            if ran and now is not None and now - parse_time(ran[-1]["finishedAt"]) > AUX_MAX_AGE:
                res = []
        if len(res) >= (PASS_WINDOW if skipped_by_ci else 1) and all(x == "pass" for x in res):
            out[c.id] = "passing"
        elif any(x == "fail" for x in res):
            out[c.id] = "flaky" if any(x == "pass" for x in res) else "failing"
        else:
            out[c.id] = "unconfirmed"
    return out


def pbt_summary(pbt_runs: list[dict], now: dt.datetime) -> dict:
    window = [r for r in pbt_runs if now - parse_time(r["finishedAt"]) <= dt.timedelta(hours=24)]
    failed = [r for r in window if r["conclusion"] != "success"]
    return {
        "runs24h": len(window),
        "failed24h": len(failed),
        "failedRuns": [r["runId"] for r in failed],
        "green24h": len(window) >= PBT_MIN_RUNS_24H and not failed,
    }


def correctness(cs: list[Case], state: dict[str, str], pbt_green: bool) -> float:
    """品質レベルの「正しさ」（0〜10）。pm/progress-report-format.md の表を線形に補う（ADR-032）。

    ベンチマーク（種別 B）は性能の側で見るので、正しさには数えない。
    """
    cs = [c for c in cs if c.kind != "B" and c.milestone != "任意"]
    if not any(state[c.id] in ENABLED for c in cs):
        return 0.0

    def rate(ms: str) -> float:
        xs = [c for c in cs if c.milestone == ms]
        return sum(state[c.id] == "passing" for c in xs) / len(xs) if xs else 1.0

    r1, r2, r3 = rate("M1"), rate("M2"), rate("M3")
    if r1 < 1:
        return 1.0 if r1 < 0.5 else 1 + 2 * (r1 - 0.5) / 0.5
    if r2 < 1:
        return 3 + 2 * r2
    if r3 < 0.9:
        return 5 + 3 * r3 / 0.9
    if r3 < 1:
        return 8 + (r3 - 0.9) / 0.1  # 8.0〜9.0
    return 10.0 if pbt_green else 9.0  # 全ケース通過でも定期 PBT が 24 時間緑でなければ 9.0 で止める


def breakdown(cs: list[Case], state: dict[str, str], pbt_green: bool, c: float, ratios: list[float]) -> dict:
    """成果物の点数の元になった値。算出式（correctness / performance）は変えず、同じ材料を表示用に並べるだけ。"""
    cs = [x for x in cs if x.kind != "B" and x.milestone != "任意"]

    def rate(ms: str) -> dict:
        xs = [x for x in cs if x.milestone == ms]
        return {"passed": sum(state[x.id] == "passing" for x in xs), "total": len(xs)}

    r = {ms: rate(ms) for ms in ("M1", "M2", "M3")}
    rr = {ms: (v["passed"] / v["total"] if v["total"] else 1.0) for ms, v in r.items()}
    counts = {k: sum(state[x.id] == k for x in cs) for k in ("passing", "unconfirmed", "flaky", "failing", "pending")}
    if not any(state[x.id] in ENABLED for x in cs):
        limit = "有効なテストが 0 件（未着手）"
    elif rr["M1"] < 1:
        limit = f"M1 の通過が {rr['M1']:.0%}（100% で 3.0 点）"
    elif rr["M2"] < 1:
        limit = f"M2 の通過が {rr['M2']:.0%}（100% で 5.0 点）"
    elif rr["M3"] < 0.9:
        limit = f"M3 の通過が {rr['M3']:.0%}（90% で 8.0 点）"
    elif rr["M3"] < 1:
        limit = f"M3 の通過が {rr['M3']:.0%}（100% で 9.0 点）"
    elif not pbt_green:
        limit = "全ケース通過。定期 PBT が 24 時間緑でないため 9.0 点で止まる（緑なら 10.0）"
    else:
        limit = "全ケース通過、定期 PBT も 24 時間緑"
    faster = sum(x < 1 for x in ratios) / len(ratios) if ratios else None
    if c < 3:
        perf_note = "正しさが 3.0 点未満のため 0.0 点（性能は正しさ 3.0 点から付く）"
    elif not ratios:
        perf_note = "ベンチマークの KSP2 比がまだ無いため 0.0 点"
    else:
        perf_note = f"KSP2 比の中央値 {statistics.median(ratios):.2f}、1.0 未満が {faster:.0%}"
    return {
        "correct": {**{ms.lower(): v for ms, v in r.items()}, "states": counts, "limit": limit},
        "perf": {"bench": len(ratios), "median": round(statistics.median(ratios), 2) if ratios else None,
                 "fasterRate": None if faster is None else round(faster, 2), "note": perf_note},
    }


def performance(c: float, ratios: list[float]) -> float:
    """品質レベルの「性能」（0〜10）。補い方は仮（ベンチマーク基盤の ADR で決め直す）。"""
    if c < 3 or not ratios:
        return 0.0
    faster = sum(r < 1 for r in ratios) / len(ratios)
    if faster == 1:
        return 10.0
    if faster >= 0.9:
        return 8 + 2 * (faster - 0.9) / 0.1
    return max(0.0, min(8.0, 4 + (1 - statistics.median(ratios)) * 8))


# ---------------------------------------------------------------- report: 出力


def fmt_now(t: dt.datetime) -> str:
    t = t.astimezone(JST)
    return f"{t.month}/{t.day} {t:%H:%M}"


INTERVAL = dt.timedelta(hours=2)  # 定期実行の間隔
COOLDOWN = (3, 9)  # 03:00〜09:00 JST は止まる


def next_run(now: dt.datetime, interval: dt.timedelta = INTERVAL) -> str:
    """次回の定期実行の見込み時刻。クールタイムに入るならその明けの同じ分にずらす。"""
    t = (now + interval).astimezone(JST)
    if COOLDOWN[0] <= t.hour < COOLDOWN[1]:
        t = t.replace(hour=COOLDOWN[1])
    return f"{fmt_now(t)}（定期実行。{COOLDOWN[0]:02d}:00〜{COOLDOWN[1]:02d}:00 はクールタイム）"


def build_report(
    prev: dict,
    cases: list[Case],
    runs: list[dict],
    now: dt.datetime,
    threads: list[dict] | None,
    ratios: list[float],
) -> dict:
    ci_runs = [r for r in runs if r.get("workflow") == "ci" and r.get("event") in ("push", "workflow_dispatch")]
    pbt_runs = [r for r in runs if r.get("workflow") == "pbt"]
    aux_runs = [r for r in runs if r.get("workflow") in AUX_WORKFLOWS]
    hourly_runs = [r for r in runs if r.get("workflow") in HOURLY_WORKFLOWS]
    state = case_states(cases, ci_runs, aux_runs + hourly_runs, now)
    pbt = pbt_summary(pbt_runs, now)
    counted = [c for c in cases if c.milestone != "任意"]  # 任意のケースは合格ラインの外
    passed = {c.id for c in counted if state[c.id] == "passing"}

    # マイルストーンの予定（start / guide / p50 / p80）・phases・goOffset・projectStart は人が決める枠。
    # てべすてん の指示なしに変えない（2026-11-26）。コマンドは前回の値をそのまま引き継ぎ、通過数だけを書く
    milestones = []
    for m in prev.get("milestones", []):
        mine = [c for c in counted if c.milestone == m["id"]]
        milestones.append({**m, "total": len(mine), "passed": sum(c.id in passed for c in mine)})

    deliverables = []
    for name, _ in DELIVERABLES:
        cs = [c for c in cases if deliverable_of(c.id) == name]
        cv = round(correctness(cs, state, pbt["green24h"]), 1)
        mine = [c for c in cs if c.milestone != "任意"]
        deliverables.append({
            "name": name,
            "c": cv,
            "p": round(performance(cv, ratios), 1),
            "passed": sum(c.id in passed for c in mine),
            "total": len(mine),
            "detail": breakdown(cs, state, pbt["green24h"], cv, ratios),
        })

    def ids(s: str) -> list[str]:
        return sorted(c.id for c in counted if state[c.id] == s)

    prev_cases = prev.get("cases", {})
    prev_enabled = {i for k in ENABLED for i in prev_cases.get(k, [])}
    prev_passing = set(prev_cases.get("passing", []))
    enabled_now = {c.id for c in counted if state[c.id] in ENABLED}
    case_block = {
        "total": len(counted),
        "passing": ids("passing"),
        "unconfirmed": ids("unconfirmed"),
        "flaky": ids("flaky"),
        "failing": ids("failing"),
        "pending": len(ids("pending")),
        "missing": len(ids("missing")),
        "ciRuns": [r["runId"] for r in sorted(ci_runs, key=lambda r: r["finishedAt"])[-PASS_WINDOW:]],
        "auxRuns": [r["runId"] for r in sorted(aux_runs, key=lambda r: r["finishedAt"])[-PASS_WINDOW:]],
        # 前回からの変化（「前回からの差分」の材料。節としては出さない）
        "newlyPassing": sorted(passed - prev_passing),
        "noLongerPassing": sorted(prev_passing - passed),
        "backToPending": sorted(prev_enabled - enabled_now),
    }

    # 設計書の章ごとの通過数（表示用）。数えるのは合格ラインの中のケースだけ。
    # 合格ラインの外（任意）は、分母に入らない未実装として別に並べる
    design = []
    for chapter, name, _ in DESIGN_AREAS:
        mine = [c for c in counted if design_area_of(c.id) == chapter]
        design.append({
            "chapter": chapter,
            "name": name,
            "passed": sum(c.id in passed for c in mine),
            "total": len(mine),
            "open": sorted(c.id for c in mine if c.id not in passed),
        })
    outside = [{"id": c.id, "state": state[c.id]} for c in cases if c.milestone == "任意"]

    threads = threads if threads is not None else prev.get("threads", [])
    hours = round(sum(t.get("hours", 0) for t in threads), 1)
    avg_c = round(sum(d["c"] for d in deliverables) / len(deliverables), 1) if deliverables else 0.0
    median = round(statistics.median(ratios), 2) if ratios else None

    hist = json.loads(json.dumps(prev.get("history") or {"labels": [], "series": []}))
    names = [f"通過したケース（全 {len(counted)}）", "正しさの平均（/10）", "KSP2 比（中央値、低いほど速い）", "稼働時間の累計"]
    units, goals = ["件", "", "×", "h"], [len(counted), 10, 1, None]
    while len(hist["series"]) < 4:
        i = len(hist["series"])
        hist["series"].append({"name": names[i], "unit": units[i], "goal": goals[i], "values": [None] * len(hist["labels"])})
    hist["series"][0].update(name=names[0], goal=len(counted))
    last_day = next((lbl.split(" ")[0] for lbl in reversed(hist["labels"]) if "/" in lbl), "")
    t = now.astimezone(JST)
    day = f"{t.month}/{t.day}"
    hist["labels"].append(f"{t:%H}" if day == last_day else f"{day} {t:%H}")
    for s, v in zip(hist["series"], [len(passed), avg_c, median, hours]):
        s["values"].append(v)
    hist["labels"] = hist["labels"][-HISTORY_KEEP:]
    for s in hist["series"]:
        s["values"] = s["values"][-HISTORY_KEEP:]

    prev_passed = (prev.get("history") or {}).get("series", [{}])[0].get("values", [None])[-1:] or [None]
    flat = prev.get("streak", {}).get("passedFlat", 0) + 1 if prev_passed[0] == len(passed) else 0

    out = dict(prev)
    out.pop("sample", None)
    # 品質レベルのバーに薄く重ねる「前回の値」。前回の deliverables の c / p をそのまま持つ。
    # 同じ分に 2 回走らせたとき（updated が同じ）は、自分の値で上書きせず前回の持ち越しを残す
    if prev.get("updated") == fmt_now(now):
        prev_deliverables = prev.get("prevDeliverables", [])
        prev_milestones = prev.get("prevMilestones", [])
    else:
        prev_deliverables = [{"name": d["name"], "c": d["c"], "p": d["p"]} for d in prev.get("deliverables", [])]
        # マイルストーンの通過数の差分用。前回の passed / total をそのまま持つ（予定の値は持たない）
        prev_milestones = [{"id": m["id"], "passed": m["passed"], "total": m["total"]} for m in prev.get("milestones", [])]
    start = prev.get("projectStart")
    if start:
        d0 = dt.datetime.fromisoformat(start).replace(tzinfo=JST)
        out["todayOffset"] = round((now - d0).total_seconds() / 86400, 2)
        # GO からの日数（ヘッダーの「GO から N 日」）。前回の値を持ち越さず、毎回 todayOffset から出す
        if prev.get("goOffset") is not None and prev.get("day") is not None:
            out["day"] = round(out["todayOffset"] - prev["goOffset"], 2)
    out.update(
        sample=False,
        previous=prev.get("updated"),
        updated=fmt_now(now),
        next=next_run(now),
        milestones=milestones,
        deliverables=deliverables,
        prevDeliverables=prev_deliverables,
        prevMilestones=prev_milestones,
        history=hist,
        threads=threads,
        cases=case_block,
        designCoverage={"areas": design, "outsideDenominator": outside},
        pbt=pbt,
        streak={"passedFlat": flat},
        generatedBy="scripts/progress/progress_report.py",
    )
    return out


def cmd_report(a: argparse.Namespace) -> int:
    repo = Path(a.repo)
    prev = json.loads(Path(a.prev).read_text(encoding="utf-8")) if a.prev and Path(a.prev).exists() else {}
    cases = read_cases(repo / "test/quality/test-cases.csv", repo / "test/quality/case-status.csv")
    runs = load_runs_from_dir(Path(a.runs_dir)) if a.runs_dir else load_runs_from_ref(a.data_ref, repo)
    if INFRA_OVERRIDES.exists():
        runs = apply_infra_overrides(runs, json.loads(INFRA_OVERRIDES.read_text(encoding="utf-8")))
    now = dt.datetime.fromisoformat(a.now) if a.now else dt.datetime.now(JST)
    if now.tzinfo is None:
        now = now.replace(tzinfo=JST)
    threads = json.loads(Path(a.threads).read_text(encoding="utf-8")) if a.threads else None
    if a.bench:
        ratios = list(json.loads(Path(a.bench).read_text(encoding="utf-8")).get("ratios", {}).values())
    else:
        # 指定が無ければ、Bench の実行記録（progress-data）から出す（ADR-128）。記録がまだ 1 件も無いときは「ベンチ無し」のまま
        ratios = list(bench_ratios(runs, now).values()) if any(r.get("bench") for r in runs) else []
    out = build_report(prev, cases, runs, now, threads, ratios)
    Path(a.out).write_text(json.dumps(out, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    c = out["cases"]
    print(
        f"{a.out}: 通過 {len(c['passing'])}/{c['total']}（確認中 {len(c['unconfirmed'])}・flaky {len(c['flaky'])}・失敗 {len(c['failing'])}・"
        f"保留 {c['pending']}・未作成 {c['missing']}）、CI {len(c['ciRuns'])} 回分、PBT 24h {out['pbt']['runs24h']} 回、"
        f"ベンチ {len(ratios)} 件"
    )
    return 0


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)

    c = sub.add_parser("collect", help="JUnit XML → 1 回分の実行記録 JSON")
    c.add_argument("--results", nargs="+", required=True, help="JUnit XML を含むディレクトリ（再帰で探す）")
    c.add_argument("--workflow", required=True, help="ci / pbt / nightly")
    c.add_argument("--run-id", required=True)
    c.add_argument("--sha", required=True)
    c.add_argument("--event", required=True)
    c.add_argument("--conclusion", required=True)
    c.add_argument("--finished-at", required=True, help="ISO 8601")
    c.add_argument("--out", required=True)
    c.set_defaults(func=cmd_collect)

    r = sub.add_parser("report", help="auto.json を書く")
    r.add_argument("--prev", help="前回の auto.json（マイルストーン・フェーズなどの枠と履歴を引き継ぐ）")
    r.add_argument("--out", required=True)
    r.add_argument("--repo", default=str(REPO), help="リポジトリのルート（test/quality/ を読む）")
    r.add_argument("--data-ref", default="origin/progress-data", help="実行記録を積んだ branch")
    r.add_argument("--runs-dir", help="data-ref の代わりに実行記録 JSON のディレクトリを読む")
    r.add_argument("--threads", help='[{"name":"スレッド名","hours":2.1}]（hours の合計だけ使う）')
    r.add_argument("--bench", help='{"ratios": {"PERF-01": 0.8}}（KSP2 比）')
    r.add_argument("--now", help="ISO 8601（既定は現在時刻、タイムゾーンなしは JST）")
    r.set_defaults(func=cmd_report)

    a = p.parse_args(argv)
    return a.func(a)


if __name__ == "__main__":
    sys.exit(main())
