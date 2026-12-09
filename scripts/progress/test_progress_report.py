#!/usr/bin/env python3
"""progress_report.py の自己テスト。python3 scripts/progress/test_progress_report.py で動く。"""

from __future__ import annotations

import datetime as dt
import json
import sys
import tempfile
from xml.sax.saxutils import escape
import textwrap
import unittest
from unittest import mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import progress_report as pr  # noqa: E402

NOW = dt.datetime(2026, 11, 26, 9, 7, tzinfo=pr.JST)


def run(run_id: str, cases: dict[str, str], hours_ago: float = 1, workflow: str = "ci", conclusion: str = "success", event: str = "push") -> dict:
    t = (NOW - dt.timedelta(hours=hours_ago)).astimezone(dt.timezone.utc)
    return {"workflow": workflow, "runId": run_id, "sha": "x", "event": event, "conclusion": conclusion, "finishedAt": t.isoformat(), "cases": cases}


def case(cid: str, ms: str = "M1", status: str = "enabled", kind: str = "E") -> pr.Case:
    return pr.Case(cid, ms, kind, status)


class CollectTest(unittest.TestCase):
    def test_junit_status_per_case(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "a").mkdir()
            (d / "a" / "TEST-a.xml").write_text(textwrap.dedent("""\
                <testsuite>
                  <testcase name="[GRD-01] 登録される" />
                  <testcase name="[GRD-02] 出力先"><failure message="x"/></testcase>
                  <testcase name="[GRD-03] 循環なし"><skipped/></testcase>
                  <testcase name="[RW-CRM-B1] cream" />
                  <testcase name="[INC-14a] 枝番" />
                  <testcase name="補助テスト" />
                </testsuite>"""), encoding="utf-8")
            # 別の Kotlin 版（matrix）では GRD-01 が落ちた → 1 つでも落ちたら fail
            (d / "b.xml").write_text('<testsuite><testcase name="[GRD-01] 登録される"><error/></testcase>'
                                     '<testcase name="[RW-CRM-B1] cream"><skipped/></testcase></testsuite>', encoding="utf-8")
            (d / "broken.xml").write_text("<testsuite>", encoding="utf-8")
            got = pr.collect_junit([d])
        self.assertEqual(got, {"GRD-01": "fail", "GRD-02": "fail", "GRD-03": "skip", "INC-14a": "pass", "RW-CRM-B1": "pass"})

    def test_remote_fetch_failure_is_infra_not_fail(self) -> None:
        # 2026-12-05 の Bench 1 回目（run 47492047031）。fixture の Kotlin 2.4.21 を Plugin Portal から取れず、ケースが実行される前に落ちた（ADR-149）
        portal = (
            "Unexpected build execution failure\n"
            "    * What went wrong:\n    Error resolving plugin [id: 'acg.fixture-settings']\n"
            "    > A problem occurred configuring project ':build-support'.\n"
            "       > Could not resolve all artifacts for configuration 'classpath'.\n"
            "          > Could not find org.jetbrains.kotlin:kotlin-stdlib:2.4.21.\n"
            "            Searched in the following locations:\n"
            "              - https://plugins.gradle.org/m2/org/jetbrains/kotlin/kotlin-stdlib/2.4.21/kotlin-stdlib-2.4.21.pom\n"
        )
        local = portal.replace("https://plugins.gradle.org/m2/", "file:/home/runner/work/build/fixture-repo/")
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "a.xml").write_text(
                "<testsuite>"
                f'<testcase name="[PERF-02] a"><failure message="x">{portal}</failure></testcase>'
                f'<testcase name="[PERF-03] b"><failure message="x">{local}</failure></testcase>'  # ローカルのリポジトリで無い = 本物
                '<testcase name="[PERF-04] c"><failure message="expected:&lt;[A]&gt; but was:&lt;[]&gt;"/></testcase>'  # 生成物が空 = 本物
                '<testcase name="[PERF-05] d"><error message="Received status code 429 from server: Too Many Requests"/></testcase>'
                '<testcase name="[PERF-06] e"><failure message="x">Read timed out</failure></testcase>'
                '<testcase name="[PERF-07] f"><failure message="x">Could not GET \'https://repo.maven.apache.org/maven2/a.pom\'</failure></testcase>'
                '<testcase name="[PERF-08] g"><failure message="x">Could not GET \'https://repo.maven.apache.org/maven2/a.pom\'</failure></testcase>'
                '<testcase name="[PERF-08] g"><failure message="ratio 1.2 > 1.0"/></testcase>'  # 本物の失敗が 1 つでもあれば fail
                '<testcase name="[PERF-09] h"><failure message="x">Read timed out</failure></testcase>'
                '<testcase name="[PERF-09] h"/>'  # infra と pass の混在は infra（全部は確かめられていない）
                "</testsuite>", encoding="utf-8")
            got = pr.collect_junit([d])
        self.assertEqual(got, {"PERF-02": "infra", "PERF-03": "fail", "PERF-04": "fail", "PERF-05": "infra", "PERF-06": "infra",
                               "PERF-07": "infra", "PERF-08": "fail", "PERF-09": "infra"})

    def test_masked_infra_failure_is_found_through_suppressed(self) -> None:
        # PERF-04 の finish（生成物が 5 段そろっているか）は、ビルドが落ちると必ず「空」で失敗し、元の失敗を隠していた。
        # measurePaired が元の失敗に finish の失敗を添える（Suppressed）ようにしたので、元の取得失敗の文面で infra と分かる
        masked = (
            "org.gradle.testkit.runner.UnexpectedBuildFailure: Unexpected build execution failure\n"
            "    > Could not GET 'https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/x/2.4.21/x-2.4.21.pom'.\n"
            "       > Received status code 429 from server: Too Many Requests\n"
            "    Suppressed: org.opentest4j.AssertionFailedError: expected:<[A]> but was:<[]>\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "a.xml").write_text(
                f'<testsuite><testcase name="[PERF-04] c"><failure message="x">{escape(masked)}</failure></testcase></testsuite>', encoding="utf-8")
            got = pr.collect_junit([d])
        self.assertEqual(got, {"PERF-04": "infra"})

    def test_collect_command_writes_record(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "r.xml").write_text('<testsuite><testcase name="[API-01] x"/></testsuite>', encoding="utf-8")
            out = d / "o" / "run.json"
            pr.main(["collect", "--results", str(d), "--workflow", "ci", "--run-id", "9", "--sha", "abc", "--event", "push",
                     "--conclusion", "success", "--finished-at", "2026-11-26T00:00:00Z", "--out", str(out)])
            rec = json.loads(out.read_text(encoding="utf-8"))
        self.assertEqual(rec["cases"], {"API-01": "pass"})
        self.assertEqual(rec["runId"], "9")


class StateTest(unittest.TestCase):
    def test_pass_only_when_last_three_runs_pass(self) -> None:
        cases = [case("A-01"), case("A-02"), case("A-03"), case("A-04", status="pending"), case("A-05", status="missing"), case("A-06"), case("A-07")]
        runs = [
            run("1", {"A-01": "fail", "A-02": "pass"}, hours_ago=4),  # 4 回前は窓の外
            run("2", {"A-01": "pass", "A-02": "pass", "A-03": "fail"}, hours_ago=3),
            run("3", {"A-01": "pass", "A-02": "fail", "A-03": "fail"}, hours_ago=2),
            run("4", {"A-01": "pass", "A-02": "pass", "A-03": "fail", "A-04": "pass", "A-07": "pass"}, hours_ago=1),  # A-07 は有効にした直後
        ]
        got = pr.case_states(cases, runs)
        self.assertEqual(got, {"A-01": "passing", "A-02": "flaky", "A-03": "failing", "A-04": "pending", "A-05": "missing", "A-06": "unconfirmed", "A-07": "unconfirmed"})

    def test_no_runs_means_nothing_passes(self) -> None:
        self.assertEqual(pr.case_states([case("A-01")], []), {"A-01": "unconfirmed"})


class AuxStateTest(unittest.TestCase):
    """CI が skip し続けるケース（種別 B・OS 別）は Bench・Nightly の直近 3 回で数える（ADR-123）。"""

    CASES = [case("B-01", kind="B"), case("B-02", kind="B"), case("B-03", kind="B"), case("B-04", kind="B"), case("A-01")]
    CI = [run(str(i), {"B-01": "skip", "B-02": "skip", "B-03": "skip", "B-04": "skip", "A-01": "pass"}, hours_ago=10 - i) for i in range(3)]

    def aux(self, rid: str, cases: dict[str, str], hours_ago: float, workflow: str = "bench") -> dict:
        return run(rid, cases, hours_ago=hours_ago, workflow=workflow, event="schedule")

    def test_three_passes_in_bench_count(self) -> None:
        aux = [self.aux(str(i), {"B-01": "pass", "B-02": "pass", "B-03": "fail"}, hours_ago=6 - i) for i in range(3)]
        aux.append(self.aux("9", {"B-02": "fail"}, hours_ago=1))  # B-02 は最新で落ちた
        got = pr.case_states(self.CASES, self.CI, aux, NOW)
        self.assertEqual(got["B-01"], "passing")
        self.assertEqual(got["B-02"], "flaky")
        self.assertEqual(got["B-03"], "failing")
        self.assertEqual(got["B-04"], "unconfirmed")  # 一度も走っていない
        self.assertEqual(got["A-01"], "passing")  # CI で走るケースは今までどおり

    def test_fewer_than_three_runs_is_unconfirmed(self) -> None:
        aux = [self.aux(str(i), {"B-01": "pass"}, hours_ago=3 - i) for i in range(2)]
        self.assertEqual(pr.case_states(self.CASES, self.CI, aux, NOW)["B-01"], "unconfirmed")

    def test_runs_that_skipped_the_case_are_not_counted(self) -> None:
        # tags で絞った Bench（別のケースだけ走った）や、mac が途中で止まった Nightly は、そのケースの数に入れない
        aux = [self.aux(str(i), {"B-01": "pass"}, hours_ago=9 - i) for i in range(3)]
        aux += [self.aux("x", {"B-01": "skip", "B-02": "pass"}, hours_ago=1, workflow="nightly")]
        self.assertEqual(pr.case_states(self.CASES, self.CI, aux, NOW)["B-01"], "passing")

    def test_stale_latest_run_is_unconfirmed(self) -> None:
        aux = [self.aux(str(i), {"B-01": "pass"}, hours_ago=24 * 5 - i) for i in range(3)]
        self.assertEqual(pr.case_states(self.CASES, self.CI, aux, NOW)["B-01"], "unconfirmed")

    def test_infra_run_is_not_in_the_window(self) -> None:
        # Bench 1 回目が取得失敗（infra）、再実行で通った。infra の回は pass にも fail にも数えず、前の回を窓に入れる（ADR-149）
        aux = [self.aux("1", {"B-01": "pass", "B-02": "pass"}, hours_ago=9), self.aux("2", {"B-01": "pass", "B-02": "pass"}, hours_ago=8),
               self.aux("3", {"B-01": "pass", "B-02": "pass"}, hours_ago=7),
               self.aux("4", {"B-01": "infra", "B-02": "infra"}, hours_ago=2), self.aux("5", {"B-01": "pass", "B-02": "fail"}, hours_ago=1)]
        got = pr.case_states(self.CASES, self.CI, aux, NOW)
        self.assertEqual(got["B-01"], "passing")  # 窓は 2・3・5。infra の 4 は外れる
        self.assertEqual(got["B-02"], "flaky")  # 実行して負けた回（5）は今までどおり数える

    def test_only_infra_runs_is_unconfirmed(self) -> None:
        aux = [self.aux(str(i), {"B-01": "infra"}, hours_ago=3 - i) for i in range(3)]
        self.assertEqual(pr.case_states(self.CASES, self.CI, aux, NOW)["B-01"], "unconfirmed")

    def test_infra_run_is_not_in_the_ci_window(self) -> None:
        ci = [run(str(i), {"A-01": "pass"}, hours_ago=6 - i) for i in range(3)] + [run("9", {"A-01": "infra"}, hours_ago=1)]
        self.assertEqual(pr.case_states([case("A-01")], ci, [], NOW)["A-01"], "passing")

    def test_override_marks_a_recorded_run_as_infra(self) -> None:
        recs = [run("7", {"B-01": "fail", "B-02": "pass", "B-03": "skip"}, hours_ago=2, workflow="bench"),
                run("7", {"B-01": "fail"}, hours_ago=1, workflow="bench")]  # 同じ runId の再実行（finishedAt が別）は直さない
        got = pr.apply_infra_overrides(recs, [{"runId": "7", "finishedAt": recs[0]["finishedAt"], "reason": "x"}])
        self.assertEqual(got[0]["cases"], {"B-01": "infra", "B-02": "pass", "B-03": "skip"})
        self.assertEqual(got[1]["cases"], {"B-01": "fail"})
        self.assertEqual(recs[0]["cases"]["B-01"], "fail")  # 元の記録は書き換えない

    def test_override_with_case_ids_marks_only_those_as_infra(self) -> None:
        # ビルドキャッシュから前回の結果が戻っただけの pass（流していない）を、ID を指定して infra にする
        recs = [run("8", {"B-01": "pass", "B-02": "pass", "B-03": "fail"}, hours_ago=1, workflow="bench")]
        got = pr.apply_infra_overrides(recs, [{"runId": "8", "finishedAt": recs[0]["finishedAt"], "cases": ["B-01", "B-03"], "reason": "x"}])
        self.assertEqual(got[0]["cases"], {"B-01": "infra", "B-02": "pass", "B-03": "infra"})

    def test_ci_result_wins_when_ci_ran_the_case(self) -> None:
        ci = [run(str(i), {"A-01": "fail"}, hours_ago=3 - i) for i in range(3)]
        aux = [self.aux(str(i), {"A-01": "pass"}, hours_ago=3 - i) for i in range(3)]
        self.assertEqual(pr.case_states([case("A-01")], ci, aux, NOW)["A-01"], "failing")


class HourlyStateTest(unittest.TestCase):
    """毎時（PBT hourly）だけが流すケース（XD-11）は、CI が skip し続けるので、毎時の実行の直近 3 回で数える（ADR-158）。"""

    CASES = [case("H-01", kind="U"), case("A-01")]
    CI = [run(str(i), {"H-01": "skip", "A-01": "pass"}, hours_ago=10 - i) for i in range(3)]

    def hourly(self, rid: str, cases: dict[str, str], hours_ago: float) -> dict:
        return run(rid, cases, hours_ago=hours_ago, workflow="pbt", event="workflow_dispatch")

    def test_three_hourly_passes_count(self) -> None:
        runs = [self.hourly(str(i), {"H-01": "pass"}, hours_ago=3 - i) for i in range(3)]
        got = pr.build_report(ReportTest.PREV, self.CASES, self.CI + runs, NOW, None, [])
        self.assertIn("H-01", got["cases"]["passing"])
        # 表示用の auxRuns は Bench・Nightly のまま（毎時の実行を混ぜない）
        self.assertEqual(got["cases"]["auxRuns"], [])

    def test_runs_that_did_not_run_the_case_are_not_counted(self) -> None:
        # 一巡する前の回は XD-11 を skip する。skip の回は窓に入れず、流した回だけで数える
        runs = [self.hourly(str(i), {"H-01": "pass"}, hours_ago=9 - i) for i in range(3)]
        runs += [self.hourly(f"s{i}", {"H-01": "skip"}, hours_ago=3 - i) for i in range(3)]
        self.assertEqual(pr.case_states(self.CASES, self.CI, runs, NOW)["H-01"], "passing")

    def test_fewer_than_three_is_unconfirmed_and_a_failure_is_not_passing(self) -> None:
        two = [self.hourly(str(i), {"H-01": "pass"}, hours_ago=2 - i) for i in range(2)]
        self.assertEqual(pr.case_states(self.CASES, self.CI, two, NOW)["H-01"], "unconfirmed")
        failed = two + [self.hourly("f", {"H-01": "fail"}, hours_ago=0.5)]
        self.assertEqual(pr.case_states(self.CASES, self.CI, failed, NOW)["H-01"], "flaky")


class CorrectnessTest(unittest.TestCase):
    def score(self, m1: tuple[int, int], m2: tuple[int, int] = (0, 0), m3: tuple[int, int] = (0, 0), pbt: bool = False, bench: int = 0) -> float:
        cases, state = [], {}
        for ms, (ok, total) in (("M1", m1), ("M2", m2), ("M3", m3)):
            for i in range(total):
                c = case(f"{ms}-{i}", ms)
                cases.append(c)
                state[c.id] = "passing" if i < ok else "failing"
        for i in range(bench):  # 落ちているベンチマークは正しさに響かない
            c = case(f"B-{i}", "M1", kind="B")
            cases.append(c)
            state[c.id] = "failing"
        return round(pr.correctness(cases, state, pbt), 2)

    def test_table(self) -> None:
        self.assertEqual(self.score((0, 4)), 1.0)  # 有効だが M1 が 50% 未満
        self.assertEqual(self.score((3, 4)), 2.0)  # 50% → 1.0、100% → 3.0 を補う
        self.assertEqual(self.score((4, 4), (1, 2)), 4.0)  # 仕様の例: M1 100%・M2 50% で 4.0
        self.assertEqual(self.score((4, 4), (2, 2), (9, 20)), 6.5)
        self.assertEqual(self.score((4, 4), (2, 2), (19, 20)), 8.5)
        self.assertEqual(self.score((4, 4), (2, 2), (20, 20)), 9.0)  # PBT が 24 時間緑でない
        self.assertEqual(self.score((4, 4), (2, 2), (20, 20), pbt=True, bench=3), 10.0)

    def test_no_cliff_between_stages(self) -> None:
        # M2 が 1 件欠けても、M3 が全部通っていれば M3 の点が M2 の通過率を掛けて入る（以前は 5.0 未満に固定。ADR-166）
        self.assertEqual(self.score((9, 9), (15, 16), (6, 6), pbt=True), 8.62)
        # 満点は全段 100% と定期 PBT 緑のときだけ。1 件欠ければ 10.0 にならない
        self.assertLess(self.score((9, 9), (15, 16), (6, 6), pbt=True), 9.0)
        # M1 が欠ければ M2・M3 は M1 の通過率で割り引かれる
        self.assertLess(self.score((8, 9), (16, 16), (6, 6), pbt=True), 8.0)
        # 単調: 通るケースが増えて点が下がらない
        for a in range(0, 16):
            self.assertLessEqual(self.score((9, 9), (a, 16), (6, 6)), self.score((9, 9), (a + 1, 16), (6, 6)))

    def test_nothing_enabled_is_zero(self) -> None:
        self.assertEqual(pr.correctness([case("A-01", status="pending")], {"A-01": "pending"}, True), 0.0)

    def test_performance(self) -> None:
        self.assertEqual(pr.performance(2.9, [0.5]), 0.0)
        self.assertEqual(pr.performance(5, []), 0.0)
        self.assertEqual(pr.performance(5, [1.0, 1.0, 1.0]), 4.0)
        self.assertEqual(pr.performance(5, [0.5] * 10), 10.0)
        self.assertAlmostEqual(pr.performance(5, [0.5] * 9 + [1.2]), 8.0)


class ScopedPerformanceTest(unittest.TestCase):
    def test_not_applicable_deliverable(self) -> None:
        self.assertEqual(pr.scoped_performance("Processor 向け API", 10.0, {"PERF-01": 0.5}, {}), (None, None))

    def test_flaky_measured_case_caps_the_score(self) -> None:
        # PERF-01〜10・MEM-02/03 のうち 2 件が flaky なら、速くても 10/12 → 8.3（flaky が満点に混ざらない）
        ids = [f"PERF-{i:02d}" for i in range(1, 11)] + ["MEM-02", "MEM-03"]
        state = {i: "passing" for i in ids}
        state["MEM-03"] = state["PERF-05"] = "flaky"
        ratios = {f"PERF-0{i}": 0.8 for i in range(1, 9)}
        score, detail = pr.scoped_performance("解析・コード生成エンジン", 10.0, ratios, state)
        self.assertAlmostEqual(score, 10 * 10 / 12, places=3)
        self.assertEqual(detail["gate"]["passed"], 10)
        self.assertEqual({x["id"] for x in detail["gate"]["notPassing"]}, {"MEM-03", "PERF-05"})
        # すべて通っていれば満点
        state = {i: "passing" for i in ids}
        self.assertEqual(pr.scoped_performance("解析・コード生成エンジン", 10.0, ratios, state)[0], 10.0)

    def test_no_ksp2_ratio_stops_at_eight(self) -> None:
        # 比のケースが無い成果物（今は無い）は、測っていないので 8.0 止まり
        scope = {"ratio": [], "gate": ["PERF-09"]}
        with mock.patch.dict(pr.PERF_SCOPE, {"既存 Processor 移植 (Rewrite)": scope}):
            score, detail = pr.scoped_performance("既存 Processor 移植 (Rewrite)", 10.0, {}, {"PERF-09": "passing"})
        self.assertEqual(score, 8.0)
        self.assertIn("測っていない", detail["note"])

    def test_rewrite_measures_native_against_ksp2(self) -> None:
        # Rewrite は Native 版の KSP2 比（PERF-11・RW-ALL-P2）で測る（ADR-175）。2 本とも 1.0 未満で満点
        state = {i: "passing" for i in ("PERF-09", "PERF-11", "RW-ALL-P2")}
        ok = {"PERF-11": 0.7, "RW-ALL-P2": 0.8, "PERF-09": 0.5}  # PERF-09 は Bridge 比なので ratio には入らない
        score, detail = pr.scoped_performance("既存 Processor 移植 (Rewrite)", 10.0, ok, state)
        self.assertEqual(score, 10.0)
        self.assertEqual(detail["bench"], 2)
        # 1 本でも KSP2 より遅ければ満点にならない。測っていない（1.0）も速くない扱い
        slow, _ = pr.scoped_performance("既存 Processor 移植 (Rewrite)", 10.0, {**ok, "RW-ALL-P2": 1.1}, state)
        self.assertLess(slow, 10.0)
        unmeasured, _ = pr.scoped_performance("既存 Processor 移植 (Rewrite)", 10.0, {"PERF-11": 1.0, "RW-ALL-P2": 1.0}, state)
        self.assertEqual(unmeasured, 4.0)
        # 測定ケースが flaky なら上限が下がる
        flaky, _ = pr.scoped_performance("既存 Processor 移植 (Rewrite)", 10.0, ok, {**state, "RW-ALL-P2": "flaky"})
        self.assertAlmostEqual(flaky, 10 * 2 / 3, places=3)

    def test_correctness_below_three_has_no_performance(self) -> None:
        self.assertEqual(pr.scoped_performance("KSP Bridge", 2.0, {"PERF-03": 0.5}, {"PERF-03": "passing"})[0], 0.0)


class DesignFeatureTest(unittest.TestCase):
    CASES = [case("A-01", kind="E"), case("A-02", kind="D"), case("RW-X-B1", kind="E"), case("A-03", kind="E")]

    def status(self, spec: str, tiers: str, want: int, st: dict[str, str]) -> dict:
        by_id = {c.id: c for c in self.CASES}
        return pr.feature_status({"id": "FT-T", "chapter": "x", "feature": "t", "cases": spec, "tiers": tiers, "want_cases": str(want)}, by_id, st)

    def test_tiers_and_thin(self) -> None:
        all_pass = {c.id: "passing" for c in self.CASES}
        self.assertEqual(self.status("A-01 A-02", "e+d", 2, all_pass)["score"], 1.0)
        # 差分のケースが通っていなければ、例示だけで半分
        self.assertEqual(self.status("A-01 A-02", "e+d", 2, {**all_pass, "A-02": "flaky"})["score"], 0.5)
        # 実用 Processor のケースが定義に無い → 定義なしとして穴に出る
        got = self.status("A-01", "e+r", 1, all_pass)
        self.assertEqual(got["score"], 0.5)
        self.assertIn("「実用 Processor」のケース未定義", got["gap"])
        # 望ましい数より薄い
        thin = self.status("A-01", "e", 4, all_pass)
        self.assertEqual(thin["score"], 0.25)
        self.assertTrue(any("薄い" in g for g in thin["gap"]))
        # ケース 0 件は「ケース未定義」で 0
        self.assertEqual(self.status("", "b", 1, all_pass)["gap"][0], "ケース未定義")

    def test_glob_expands_prefix(self) -> None:
        self.assertEqual(pr.expand_cases("A-01 KSPT-*", ["A-01", "KSPT-X", "KSPT-Y", "B-01"]), ["A-01", "KSPT-X", "KSPT-Y"])

    def test_feature_map_matches_inventory(self) -> None:
        # 機能マップのケース ID・成果物・証拠の種類が、実際の一覧と合っている（書き間違いで穴が隠れない）
        cases = pr.read_cases(pr.REPO / "test/quality/test-cases.csv", pr.REPO / "test/quality/case-status.csv")
        ids = {c.id for c in cases}
        features = pr.read_features(pr.REPO / "test/quality/design-features.csv")
        self.assertGreater(len(features), 50)
        seen = set()
        for f in features:
            self.assertNotIn(f["id"], seen)
            seen.add(f["id"])
            self.assertIn(f["deliverable"], pr.DELIVERABLE_KEYS, f["id"])
            for t in f["tiers"].split("+"):
                self.assertIn(t, pr.FEATURE_TIERS, f["id"])
            for i in pr.expand_cases(f["cases"], sorted(ids)):
                self.assertIn(i, ids, f"{f['id']}: 一覧に無いケース {i}")
            self.assertGreaterEqual(int(f["want_cases"]), 1, f["id"])
        # すべての成果物に 1 つ以上の機能がある
        self.assertEqual({f["deliverable"] for f in features}, set(pr.DELIVERABLE_KEYS))

    def test_perf_scope_matches_inventory(self) -> None:
        cases = pr.read_cases(pr.REPO / "test/quality/test-cases.csv", pr.REPO / "test/quality/case-status.csv")
        kinds = {c.id: c.kind for c in cases}
        names = {n for n, _ in pr.DELIVERABLES}
        for name, scope in pr.PERF_SCOPE.items():
            self.assertIn(name, names)
            for i in scope["gate"]:
                self.assertEqual(kinds.get(i), "B", f"{name}: {i} は種別 B のケースでない")
            for i in scope["ratio"]:
                self.assertIn(i, scope["gate"])
                self.assertIn(i, pr.BENCH_KSP2_CASES)


class CatalogCoverageTest(unittest.TestCase):
    def test_counts_verified_required_values(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            q = Path(tmp) / "test" / "quality" / "catalog"
            q.mkdir(parents=True)
            (q / "dimensions.toml").write_text(
                '[dim."kt.decl"]\ntitle="x"\nscope="all"\nvalues=[{id="class",required=true},{id="object",required=true},{id="data",required=false}]\n'
                '[dim."room.feature"]\ntitle="y"\nscope="room"\nvalues=[{id="Dao",required=true}]\n', encoding="utf-8")
            (q / "index.json").write_text(json.dumps({"schema": 1, "patterns": [
                {"id": "A", "status": "verified", "tags": ["kt.decl=class"]},
                {"id": "B", "status": "candidate", "tags": ["kt.decl=object", "room.feature=Dao"]}]}), encoding="utf-8")
            got = pr.catalog_coverage(Path(tmp))
        self.assertEqual((got["all"]["covered"], got["all"]["total"]), (1, 2))  # candidate は数えない
        self.assertEqual(got["all"]["missing"], ["kt.decl=object"])
        self.assertEqual((got["room"]["covered"], got["room"]["total"]), (0, 1))


class BenchRatioTest(unittest.TestCase):
    TSV = (
        "case\tsubject\tbaseline\tsubjectMedianMs\tbaselineMedianMs\tratio\n"
        "PERF-02\tF-JVM warm/Bridge\tF-JVM warm/Ksp2\t1\t1\t0.9000\n"
        "PERF-05\tmodify/Bridge\tmodify/Ksp2\t1\t1\t0.8000\n"
        "PERF-05\tadd/Bridge\tadd/Ksp2\t1\t1\t1.1000\n"
        "PERF-09\tF-LARGE-1000/Native\tF-LARGE-1000/Bridge\t1\t1\t0.6000\n"
        "RW-ALL-P1\tCRM/jvm/B\tCRM/jvm/K\t1\t1\t0.6000\n"
    )

    def test_collect_keeps_only_ksp2_ratios(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "bench-1" / "build" / "acg" / "bench" / "results.tsv"
            f.parent.mkdir(parents=True)
            f.write_text(self.TSV, encoding="utf-8")
            got = pr.collect_bench([Path(tmp)])
        self.assertEqual(got, {"PERF-02": [0.9], "PERF-05": [0.8, 1.1], "RW-ALL-P1": [0.6]})

    def test_collect_command_writes_bench(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            res = Path(tmp) / "results" / "b"
            res.mkdir(parents=True)
            (res / "results.tsv").write_text(self.TSV, encoding="utf-8")
            out = Path(tmp) / "r.json"
            pr.main(["collect", "--results", str(res.parent), "--workflow", "bench", "--run-id", "1", "--sha", "x",
                     "--event", "schedule", "--conclusion", "failure", "--finished-at", "2026-11-26T00:00:00Z", "--out", str(out)])
            self.assertEqual(json.loads(out.read_text(encoding="utf-8"))["bench"]["PERF-05"], [0.8, 1.1])

    def bench(self, rid: str, hours_ago: float, rows: dict[str, list[float]]) -> dict:
        return {**run(rid, {}, hours_ago, workflow="bench"), "bench": rows}

    def test_worst_row_then_median_of_last_three(self) -> None:
        runs = [
            self.bench("1", 30, {"PERF-02": [1.2]}),
            self.bench("2", 20, {"PERF-02": [0.8], "PERF-05": [0.8, 1.1]}),
            self.bench("3", 10, {"PERF-02": [0.9]}),
            self.bench("4", 1, {"PERF-02": [0.95]}),
        ]
        got = pr.bench_ratios(runs, NOW)
        self.assertEqual(got["PERF-02"], 0.9)  # 直近 3 回（0.8・0.9・0.95）の中央値
        self.assertEqual(got["PERF-05"], 1.1)  # 複数の行は最も遅いもの

    def test_unmeasured_or_stale_is_not_faster(self) -> None:
        got = pr.bench_ratios([self.bench("1", 24 * 4, {"PERF-02": [0.5]})], NOW)
        self.assertEqual(set(got), set(pr.BENCH_KSP2_CASES))
        self.assertTrue(all(v == 1.0 for v in got.values()))

    def test_report_reads_ratios_from_runs(self) -> None:
        rows = {c: [0.5] for c in pr.BENCH_KSP2_CASES}
        prev = {"milestones": [], "deliverables": []}
        out = pr.build_report(prev, [case("GRD-01")], [self.bench("1", 1, rows)], NOW, None, list(pr.bench_ratios([self.bench("1", 1, rows)], NOW).values()))
        self.assertEqual(out["history"]["series"][2]["values"][-1], 0.5)


class DeliverableTest(unittest.TestCase):
    def test_every_inventory_case_has_one_deliverable(self) -> None:
        cases = pr.read_cases(pr.REPO / "test/quality/test-cases.csv", pr.REPO / "test/quality/case-status.csv")
        self.assertGreater(len(cases), 200)
        missing = [c.id for c in cases if pr.deliverable_of(c.id) is None]
        self.assertEqual(missing, [], "DELIVERABLES に区分を足す")

    def test_bridge_and_rewrite_split(self) -> None:
        self.assertEqual(pr.deliverable_of("RW-CRM-B1"), "既存 Processor 移植 (Bridge)")
        self.assertEqual(pr.deliverable_of("RW-CRM-N2"), "既存 Processor 移植 (Rewrite)")
        self.assertEqual(pr.deliverable_of("RW-CMB-02"), "既存 Processor 移植 (Rewrite)")
        self.assertEqual(pr.deliverable_of("RW-ALL-P1"), "既存 Processor 移植 (Bridge)")
        self.assertEqual(pr.deliverable_of("RW-ALL-P2"), "既存 Processor 移植 (Rewrite)")
        self.assertEqual(pr.deliverable_of("BINC-01"), "KSP Bridge")
        self.assertEqual(pr.deliverable_of("BIN-01"), "KSP Bridge")
        self.assertEqual(pr.deliverable_of("INC-14a"), "解析・コード生成エンジン")


class DesignAreaTest(unittest.TestCase):
    def test_every_inventory_case_has_one_design_area(self) -> None:
        cases = pr.read_cases(pr.REPO / "test/quality/test-cases.csv", pr.REPO / "test/quality/case-status.csv")
        missing = [c.id for c in cases if pr.design_area_of(c.id) is None]
        self.assertEqual(missing, [], "DESIGN_AREAS に区分を足す")

    def test_design_area_examples(self) -> None:
        self.assertEqual(pr.design_area_of("BINC-01"), "11")
        self.assertEqual(pr.design_area_of("BIN-01"), "11")
        self.assertEqual(pr.design_area_of("KSPT-JavaModifiers"), "11")
        self.assertEqual(pr.design_area_of("RW-ALL-P1"), "15.3")
        self.assertEqual(pr.design_area_of("XD-11"), "15")

    def test_report_has_design_coverage_and_optional_cases_outside(self) -> None:
        cases = [case("API-01"), case("GRD-01"), case("RW-KIN-N1", "任意", "pending")]
        runs = [run(str(i), {"API-01": "pass", "GRD-01": "pass"}, hours_ago=i) for i in (1, 2, 3)]
        out = pr.build_report({"milestones": [], "deliverables": []}, cases, runs, NOW, None, [])
        areas = {a["chapter"]: a for a in out["designCoverage"]["areas"]}
        self.assertEqual((areas["7.2"]["passed"], areas["7.2"]["total"]), (1, 1))
        self.assertEqual((areas["15.3"]["passed"], areas["15.3"]["total"]), (0, 0))
        self.assertEqual(out["designCoverage"]["outsideDenominator"], [{"id": "RW-KIN-N1", "state": "pending"}])


class ReportTest(unittest.TestCase):
    PREV = {
        "updated": "11/26 07:07",
        "projectStart": "2026-11-24",
        "milestones": [{"id": "M1", "name": "最小限動く", "passed": 0, "total": 1}],
        "history": {"labels": ["11/26 07"], "series": [{"name": "x", "unit": "件", "goal": 1, "values": [2]}]},
        "threads": [{"name": "サンプルのスレッド", "hours": 1.5}],
        "phases": [{"id": "P1"}],
        "cases": {"passing": ["API-01", "API-02"], "flaky": [], "failing": ["API-03"]},
        "streak": {"passedFlat": 2},
    }

    def test_day_since_go(self) -> None:
        # GO からの日数は前回の値を持ち越さず、todayOffset - goOffset で出し直す
        prev = {**self.PREV, "goOffset": 1.0, "day": 0.1}
        out = pr.build_report(prev, [case("API-01")], [], NOW, None, [])
        self.assertEqual(out["day"], 1.38)
        # GO 前（day が null）のままなら変えない
        out = pr.build_report({**self.PREV, "goOffset": 1.0, "day": None}, [case("API-01")], [], NOW, None, [])
        self.assertIsNone(out["day"])

    def test_report(self) -> None:
        cases = [case("API-01"), case("API-02"), case("API-03", status="pending"), case("API-04"), case("API-05", "任意")]
        runs = [run(str(i), {"API-01": "pass", "API-02": "fail", "API-04": "pass"}, hours_ago=i) for i in (1, 2, 3)]
        runs.append(run("pr", {"API-02": "pass"}, event="pull_request"))  # PR の実行は数えない
        runs += [run(f"p{i}", {}, hours_ago=i, workflow="pbt") for i in range(22)]
        runs.append(run("old", {}, hours_ago=30, workflow="pbt", conclusion="failure"))  # 24 時間より前
        out = pr.build_report(self.PREV, cases, runs, NOW, None, [])

        self.assertEqual(out["updated"], "11/26 09:07")
        self.assertEqual(out["previous"], "11/26 07:07")
        self.assertEqual(out["todayOffset"], 2.38)
        self.assertEqual(out["phases"], [{"id": "P1"}])  # フェーズなどの枠は前回から引き継ぐ
        self.assertEqual(out["milestones"][0]["passed"], 2)
        self.assertEqual(out["milestones"][0]["total"], 4)  # 任意は数えない
        c = out["cases"]
        self.assertEqual(c["passing"], ["API-01", "API-04"])
        self.assertEqual(c["failing"], ["API-02"])
        self.assertEqual(c["pending"], 1)
        self.assertEqual(c["ciRuns"], ["3", "2", "1"])
        self.assertEqual(c["newlyPassing"], ["API-04"])
        self.assertEqual(c["noLongerPassing"], ["API-02"])
        self.assertEqual(c["backToPending"], ["API-03"])
        self.assertTrue(out["pbt"]["green24h"])
        self.assertEqual(out["streak"], {"passedFlat": 3})  # 通過数 2 → 2 で横ばい
        api = next(d for d in out["deliverables"] if d["name"] == "Processor 向け API")
        self.assertEqual((api["passed"], api["total"]), (2, 4))
        self.assertEqual(api["c"], 1.0)  # M1 50%
        self.assertEqual(out["history"]["labels"], ["11/26 07", "09"])
        self.assertEqual(out["history"]["series"][0]["values"], [2, 2])
        self.assertEqual(out["history"]["series"][0]["name"], "通過したケース（全 4）")
        self.assertEqual(out["history"]["series"][3]["values"], [None, 1.5])
        self.assertNotIn("sample", {k for k, v in out.items() if v is True})

    def test_previous_deliverables_for_faint_bar(self) -> None:
        # 品質レベルのバーの下地（前回の値）。前回の c / p をそのまま持つ
        prev = {**self.PREV, "deliverables": [{"name": "Processor 向け API", "c": 4.7, "p": 0.0, "passed": 1, "total": 2}]}
        out = pr.build_report(prev, [case("API-01")], [], NOW, None, [])
        self.assertEqual(out["prevDeliverables"], [{"name": "Processor 向け API", "c": 4.7, "p": 0.0}])
        # 同じ分にもう一度走らせても、前回の値は自分の値で上書きしない
        again = pr.build_report(out, [case("API-01")], [], NOW, None, [])
        self.assertEqual(again["prevDeliverables"], out["prevDeliverables"])

    def test_deliverable_breakdown(self) -> None:
        # 点数の元になった値（算出式は変えず、材料を並べるだけ）
        out = pr.build_report(self.PREV, [case("API-01"), case("API-02")], [], NOW, None, [])
        api = next(d for d in out["deliverables"] if d["name"] == "Processor 向け API")
        det = api["detail"]
        self.assertEqual(det["correct"]["m1"]["total"], 2)
        self.assertIn("M1", det["correct"]["limit"])
        # API には性能の測定が無い（対象外）。states には B を含めず、B は measured に分ける（ADR-166）
        self.assertFalse(det["perf"]["applicable"])
        self.assertTrue(api["pNA"])
        self.assertEqual(det["measured"], {"passed": 0, "total": 0, "states": det["measured"]["states"], "notPassing": []})
        # 性能の対象の成果物（エンジン）は、ベンチが無ければ 0.0 点
        eng = next(d for d in out["deliverables"] if d["name"] == "解析・コード生成エンジン")
        self.assertEqual(eng["p"], 0.0)

    def test_previous_milestones_for_diff(self) -> None:
        # マイルストーンの通過数の差分用。前回の passed / total だけを持ち、予定の値は持たない
        prev = {**self.PREV, "milestones": [{"id": "M1", "name": "最小限動く", "guide": 3, "p50": 4.5, "p80": 5.5, "start": 0, "passed": 7, "total": 9}]}
        out = pr.build_report(prev, [case("API-01")], [], NOW, None, [])
        self.assertEqual(out["prevMilestones"], [{"id": "M1", "passed": 7, "total": 9}])
        again = pr.build_report(out, [case("API-01")], [], NOW, None, [])
        self.assertEqual(again["prevMilestones"], out["prevMilestones"])

    def test_schedule_is_never_changed(self) -> None:
        # マイルストーンの予定（薄い帯）は人の指示なしに変えない（てべすてん、2026-11-26）
        prev = {**self.PREV, "goOffset": 7,
                "milestones": [{"id": "M1", "name": "最小限動く", "guide": 3, "p50": 4.5, "p80": 5.5, "start": 0, "passed": 0, "total": 1}],
                "phases": [{"id": "P1", "name": "検証", "start": 4, "end": 6, "state": "次"}]}
        out = pr.build_report(prev, [case("API-01")], [], NOW, None, [])
        keys = ("id", "name", "guide", "p50", "p80", "start")
        self.assertEqual([{k: m[k] for k in keys} for m in out["milestones"]], [{k: m[k] for k in keys} for m in prev["milestones"]])
        self.assertEqual(out["phases"], prev["phases"])
        self.assertEqual((out["goOffset"], out["projectStart"]), (7, "2026-11-24"))

    def test_report_command_from_runs_dir(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "runs" / "ci").mkdir(parents=True)
            (d / "runs" / "ci" / "1.json").write_text(json.dumps(run("1", {"GRD-01": "pass"})), encoding="utf-8")
            prev = d / "auto.json"
            prev.write_text(json.dumps(self.PREV), encoding="utf-8")
            out = d / "out.json"
            pr.main(["report", "--prev", str(prev), "--out", str(out), "--runs-dir", str(d / "runs"), "--now", "2026-11-26T09:07"])
            got = json.loads(out.read_text(encoding="utf-8"))
        self.assertEqual(got["generatedBy"], "scripts/progress/progress_report.py")
        self.assertEqual(len(got["deliverables"]), len(pr.DELIVERABLES))
        self.assertEqual(got["cases"]["total"], got["history"]["series"][0]["goal"])



class NextRunTest(unittest.TestCase):
    def test_next_advances_by_interval(self) -> None:
        now = dt.datetime(2026, 11, 26, 9, 9, tzinfo=pr.JST)
        self.assertTrue(pr.next_run(now).startswith("11/26 11:09"))

    def test_next_skips_cooldown(self) -> None:
        now = dt.datetime(2026, 11, 26, 1, 7, tzinfo=pr.JST)
        self.assertTrue(pr.next_run(now).startswith("11/26 09:07"))

    def test_report_overwrites_stale_next(self) -> None:
        now = dt.datetime(2026, 11, 26, 13, 0, tzinfo=pr.JST)
        out = pr.build_report({"next": "11/26 09:07（古い）"}, [], [], now, None, [])
        self.assertTrue(out["next"].startswith("11/26 15:00"))

if __name__ == "__main__":
    unittest.main()
