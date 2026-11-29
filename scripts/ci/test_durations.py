#!/usr/bin/env python3
"""Gradle のテスト結果（JUnit XML）から、モジュール別・クラス別の所要時間を集めて表にする（ACG-86、ADR-106）。

CI の build / e2e job が終わった後に流し、どのクラスが時間を食っているかを job の要約（GITHUB_STEP_SUMMARY）とログに残す。
タイムアウトで落ちた job の原因を、ログからすぐ追えるようにするのが目的。

使い方:
  python3 scripts/ci/test_durations.py [--root .] [--top 15]
"""
from __future__ import annotations

import argparse
import os
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


def collect(root: Path) -> list[dict]:
    """`**/build/test-results/**/*.xml` を読み、テストクラス（testsuite）ごとの結果を返す。"""
    rows = []
    for path in sorted(root.glob("**/build/test-results/**/*.xml")):
        try:
            suite = ET.parse(path).getroot()
        except ET.ParseError:
            continue
        if suite.tag != "testsuite":
            continue
        # <root>/<module>/build/test-results/<task>/x.xml。モジュールはパスの "build" の手前
        parts = path.relative_to(root).parts
        module = "/".join(parts[: parts.index("build")]) if "build" in parts else "?"
        cases = [(c.get("name", "?"), float(c.get("time", "0"))) for c in suite.findall("testcase")]
        rows.append(
            {
                "module": module or ".",
                "class": suite.get("name", path.stem),
                "tests": int(suite.get("tests", "0")),
                "failures": int(suite.get("failures", "0")) + int(suite.get("errors", "0")),
                "skipped": int(suite.get("skipped", "0")),
                "time": float(suite.get("time", "0")),
                "cases": cases,
            }
        )
    return rows


def render(rows: list[dict], top: int) -> str:
    if not rows:
        return "テスト結果（build/test-results の XML）が見つからなかった。\n"
    out = []
    by_module: dict[str, dict] = {}
    for r in rows:
        m = by_module.setdefault(r["module"], {"classes": 0, "tests": 0, "failures": 0, "skipped": 0, "time": 0.0})
        m["classes"] += 1
        for k in ("tests", "failures", "skipped", "time"):
            m[k] += r[k]
    out.append("### モジュール別\n")
    out.append("| モジュール | クラス | テスト | 失敗 | skip | 時間(分) |")
    out.append("|---|---:|---:|---:|---:|---:|")
    for name, m in sorted(by_module.items(), key=lambda kv: -kv[1]["time"]):
        out.append(f"| {name} | {m['classes']} | {m['tests']} | {m['failures']} | {m['skipped']} | {m['time'] / 60:.1f} |")
    out.append("")
    out.append(f"### 遅いクラス（上位 {top}）\n")
    out.append("| クラス | テスト | 時間(分) |")
    out.append("|---|---:|---:|")
    for r in sorted(rows, key=lambda r: -r["time"])[:top]:
        out.append(f"| {r['module']}: {r['class']} | {r['tests']} | {r['time'] / 60:.1f} |")
    out.append("")
    cases = [(c[1], r["class"], c[0]) for r in rows for c in r["cases"]]
    out.append(f"### 遅いテスト（上位 {top}）\n")
    out.append("| テスト | 時間(秒) |")
    out.append("|---|---:|")
    for time, cls, name in sorted(cases, reverse=True)[:top]:
        out.append(f"| {cls.rsplit('.', 1)[-1]}: {name[:90]} | {time:.0f} |")
    out.append("")
    return "\n".join(out) + "\n"


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", default=".")
    parser.add_argument("--top", type=int, default=15)
    args = parser.parse_args(argv)
    text = render(collect(Path(args.root)), args.top)
    sys.stdout.write(text)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write("## テストの所要時間\n\n" + text)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
