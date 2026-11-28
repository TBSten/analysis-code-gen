#!/usr/bin/env python3
"""性能の退行検出（PERF-10、ADR-037・ADR-084）

使い方:
    python3 scripts/bench/check_regression.py <基準.tsv> <今回.tsv> [--threshold 0.10]

`build/acg/bench/results.tsv`（ケース ID・比べる側・基準・中央値 2 つ・比）を 2 つ比べる。
同じ（ケース ID, 比べる側のラベル）の中央値（subjectMedianMs）が、基準より threshold（既定 10%）以上遅いと終了コード 1。
片方にしか無い行は比べられないので、注意として出すだけで失敗にしない。
同じ行が複数あるとき（再計測）は、基準も今回も最後の行を使う。

終了コード: 0 = 退行なし / 1 = 退行あり / 2 = 入力が読めない
"""

from __future__ import annotations

import argparse
import csv
import sys
from pathlib import Path


def read(path: Path) -> dict[tuple[str, str], float]:
    rows: dict[tuple[str, str], float] = {}
    with path.open(newline="", encoding="utf-8") as f:
        for row in csv.DictReader(f, delimiter="\t"):
            try:
                rows[(row["case"], row["subject"])] = float(row["subjectMedianMs"])
            except (KeyError, TypeError, ValueError) as e:
                sys.exit(f"{path}: 読めない行 {row}（{e}）")
    return rows


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("baseline", type=Path, help="前回（基準）の results.tsv")
    parser.add_argument("current", type=Path, help="今回の results.tsv")
    parser.add_argument("--threshold", type=float, default=0.10, help="これ以上遅くなったら退行（既定 0.10 = 10%%）")
    args = parser.parse_args()
    for p in (args.baseline, args.current):
        if not p.is_file():
            print(f"{p} が無い", file=sys.stderr)
            return 2

    baseline = read(args.baseline)
    current = read(args.current)
    regressions = 0
    print(f"{'case':<10} {'subject':<36} {'基準 ms':>10} {'今回 ms':>10} {'変化':>8}")
    for key in sorted(current):
        case, subject = key
        if key not in baseline:
            print(f"{case:<10} {subject:<36} {'-':>10} {current[key]:>10.1f} {'新規':>8}")
            continue
        base, now = baseline[key], current[key]
        change = (now - base) / base if base > 0 else 0.0
        # 浮動小数点の誤差で境界（ちょうど 10% 遅い）が抜けないよう、わずかに下駄を履かせる
        bad = change >= args.threshold - 1e-9
        regressions += bad
        print(f"{case:<10} {subject:<36} {base:>10.1f} {now:>10.1f} {change:>+7.1%}{'  退行' if bad else ''}")
    for key in sorted(set(baseline) - set(current)):
        print(f"{key[0]:<10} {key[1]:<36} {baseline[key]:>10.1f} {'-':>10} {'今回なし':>8}")
    if regressions:
        print(f"\n{regressions} 件が基準より {args.threshold:.0%} 以上遅くなった", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
