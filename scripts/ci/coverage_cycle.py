#!/usr/bin/env python3
"""毎時の三者差分（XD）が持ち回る網羅の記録が、一巡したかを調べる（ADR-126）。

    coverage_cycle.py <.pbt-state/coverage> [--hours 24] [--versions 2.4.0,2.4.21 ...]

記録は `<dir>/<Kotlin の版>/<UTC の yyyyMMddHH>/*.tsv`。ADR-055 の割り当て（区画 = 時 % 24、版 = (時 + 日) % 版の数）では、
どの版も 24 の区画（時）を一度ずつ通れば「その版の一巡」になる。XD-11 は一巡する前は足りないのが当たり前なので、
全版が一巡したときだけ `complete` を、そうでないときは版ごとの残りを出す。版の一覧は `scripts/kotlin-versions.py matrix full`。
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path


def full_versions(root: Path) -> list:
    out = subprocess.run(
        [sys.executable, str(root / "scripts" / "kotlin-versions.py"), "matrix", "full"],
        check=True,
        capture_output=True,
        text=True,
    ).stdout
    return json.loads(out)


def covered_hours(version_dir: Path) -> set:
    """記録のある時（0〜23）。空のディレクトリ（tsv が 1 つも無い）は数えない。"""
    hours = set()
    if not version_dir.is_dir():
        return hours
    for stamp in version_dir.iterdir():
        name = stamp.name
        if not (stamp.is_dir() and len(name) == 10 and name.isdigit()):
            continue
        if any(f.suffix == ".tsv" for f in stamp.iterdir()):
            hours.add(int(name[-2:]))
    return hours


def next_missing(coverage: Path, versions: list, hours: int):
    """まだ記録の無い（区画, 版）の最初の 1 つ。区画（時）の小さい順に、版は一覧の順。全部そろっていれば None。
    毎時の job が「次に回す区画と版」を決めるのに使う（ADR-142）。"""
    have = {v: covered_hours(coverage / v) for v in versions}
    for hour in range(hours):
        for v in versions:
            if hour not in have[v]:
                return v, hour
    return None


def report(coverage: Path, versions: list, hours: int) -> tuple:
    lines = []
    complete = True
    for v in versions:
        have = covered_hours(coverage / v)
        missing = hours - len(have)
        if missing > 0:
            complete = False
            lines.append(f"{v}: あと {missing} 区画（{len(have)}/{hours}）")
        else:
            lines.append(f"{v}: 一巡した（{len(have)}/{hours}）")
    return complete, lines


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("coverage", type=Path)
    ap.add_argument("--hours", type=int, default=24)
    ap.add_argument("--versions", nargs="*")
    ap.add_argument("--next", action="store_true", help="次に回す「<版> <区画>」を 1 行で出す（全部そろっていれば何も出さない）")
    args = ap.parse_args(argv)
    versions = args.versions or full_versions(Path(__file__).resolve().parents[2])
    if args.next:
        pick = next_missing(args.coverage, versions, args.hours)
        if pick:
            print(f"{pick[0]} {pick[1]}")
        return 0
    complete, lines = report(args.coverage, versions, args.hours)
    print("\n".join(lines))
    if complete:
        print("complete")
    else:
        print("incomplete")
    return 0


if __name__ == "__main__":
    sys.exit(main())
