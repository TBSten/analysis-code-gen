#!/usr/bin/env python3
"""毎時の三者差分（XD）が持ち回る網羅の記録を調べ、次に回す（版, 区画）を選ぶ（ADR-126・142・158）。

    coverage_cycle.py <.pbt-state/coverage> [--shards 24] [--window-hours 120] [--versions 2.4.0 ...]   # 一巡したか
    coverage_cycle.py <...> --next [--count 2]     # 次に回す「<版> <区画>[,<区画>]」を 1 行で出す
    coverage_cycle.py <...> --migrate              # 古い名前（<yyyyMMdd><区画>）の記録を新しい名前に直す
    coverage_cycle.py <...> --prune                # 同じ（版, 区画）の古い記録と、窓より十分古い記録を消す
    coverage_cycle.py <...> --require-needs        # 一巡したか。xd11-needs.json（足りないラベルを出す区画）が無い・空でないときも未完とする

記録は `<dir>/<Kotlin の版>/<UTC の yyyyMMddHH>-s<区画>[.<区画>]/*.tsv`。名前の日時は記録した（実行を始めた）時刻、区画は
その回が網羅層で回した区画（1 回で 2 区画回すので `s03.14` のように並べる。ADR-158）。区画は時刻と無関係に選ぶ（ADR-142）。
XD-11 は「直近 `window-hours`（= 版の数 × 24）時間の記録」だけを数えるので、ここでも同じ窓で「一巡した」を判定する。
一巡 = どの版にも、窓の中に記録のある区画が 24 そろった。版の一覧は `scripts/kotlin-versions.py matrix full`。

区画の記録が「そろっている」だけでは、入力が変わる前の古いコードの記録（いまの ID を出していない）も数えてしまい、XD-11 が見るラベルが
足りないまま「一巡した」になる（2026-12-09）。そこで、毎時の job が記録を足したあとに Kotlin の補助テスト（XdCoverageNeedsTest）で
「窓の中でまだ出ていないラベル」を求め、それを出せる区画を `<dir>/xd11-needs.json`（`{"<版>": [区画, ...]}`、先頭ほど優先）に書く。
`--next` はその区画を先に選び、一巡の判定（`--require-needs`）は「足りないラベルが無い」ことも要る（ADR-176）。
"""
import argparse
import datetime as dt
import json
import re
import subprocess
import sys
import time
from pathlib import Path

RECORD = re.compile(r"^(\d{10})-s(\d{2}(?:\.\d{2})*)$")
# ADR-142〜157 の名前: UTC の yyyyMMdd + 区画 2 桁（時刻は日付までしか分からない）
LEGACY = re.compile(r"^(\d{8})(\d{2})$")

# 足りないラベルを出す区画の記録（Kotlin の XdCoverageNeedsTest が書く）。coverage の直下に置くので、記録と一緒に branch pbt-coverage へ持ち回る
NEEDS_FILE = "xd11-needs.json"

DEFAULT_WINDOW_HOURS = 120
# 窓より十分古い記録だけを消す（窓の端で XD-11 が数える記録を消さない余裕）
PRUNE_MARGIN_HOURS = 24


def full_versions(root: Path) -> list:
    out = subprocess.run(
        [sys.executable, str(root / "scripts" / "kotlin-versions.py"), "matrix", "full"],
        check=True,
        capture_output=True,
        text=True,
    ).stdout
    return json.loads(out)


def hour_index(stamp: str) -> int:
    """yyyyMMddHH（UTC）→ エポックからの時間数。"""
    t = dt.datetime.strptime(stamp, "%Y%m%d%H").replace(tzinfo=dt.timezone.utc)
    return int(t.timestamp() // 3600)


def now_hour_index() -> int:
    return int(time.time() // 3600)


def parse_record(name: str):
    """記録のディレクトリ名 → (時間の番号, 区画のタプル)。新しい名前でなければ None。"""
    m = RECORD.match(name)
    if not m:
        return None
    return hour_index(m.group(1)), tuple(int(x) for x in m.group(2).split("."))


def records(version_dir: Path) -> list:
    """[(時間の番号, 区画のタプル, ディレクトリ)]。tsv が 1 つも無いディレクトリは数えない。"""
    out = []
    if not version_dir.is_dir():
        return out
    for d in version_dir.iterdir():
        parsed = parse_record(d.name)
        if parsed is None or not d.is_dir():
            continue
        if any(f.suffix == ".tsv" for f in d.iterdir()):
            out.append((parsed[0], parsed[1], d))
    return out


def latest_by_shard(version_dir: Path, window_hours: int, now_h: int) -> dict:
    """窓の中にある記録の、区画 → いちばん新しい時間の番号。窓の外の記録は無いものとして扱う。"""
    latest = {}
    for h, shards, _ in records(version_dir):
        if now_h - h >= window_hours or h > now_h:
            continue
        for s in shards:
            if s not in latest or h > latest[s]:
                latest[s] = h
    return latest


def read_needs(coverage: Path):
    """版 → 足りないラベルを出す区画（先頭ほど優先）。ファイルが無い・読めないときは None（「分からない」。空とは違う）。"""
    f = coverage / NEEDS_FILE
    try:
        data = json.loads(f.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    if not isinstance(data, dict):
        return None
    return {str(v): [int(s) for s in shards] for v, shards in data.items()}


def report(
    coverage: Path,
    versions: list,
    shards: int,
    window_hours: int,
    now_h: int,
    needs=None,
    require_needs: bool = False,
) -> tuple:
    """(一巡したか, 版ごとの 1 行の説明)。

    区画の記録が窓の中に 24 そろうことに加えて、needs（版 → 足りないラベルを出す区画）が空であることを `require_needs` のとき要る。
    needs が None（ファイルが無い）なら、`require_needs` のときは未完、そうでなければ区画の記録だけで判定する。
    """
    lines = []
    complete = True
    for v in versions:
        have = latest_by_shard(coverage / v, window_hours, now_h)
        missing = shards - sum(1 for s in range(shards) if s in have)
        if missing > 0:
            complete = False
            lines.append(f"{v}: あと {missing} 区画（{shards - missing}/{shards}）")
        elif needs is not None and needs.get(v):
            complete = False
            lines.append(f"{v}: 区画はそろったが、足りないラベルがある（出せる区画 {','.join(str(s) for s in needs[v])} を回し直す）")
        elif needs is None and require_needs:
            complete = False
            lines.append(f"{v}: 区画はそろったが、足りないラベルの記録（{NEEDS_FILE}）が無い")
        else:
            lines.append(f"{v}: 一巡した（{shards}/{shards}）")
    return complete, lines


def pick_next(
    coverage: Path,
    versions: list,
    shards: int,
    window_hours: int,
    now_h: int,
    count: int = 1,
    needs=None,
) -> list:
    """次に回す [(版, [区画, ...])]。足りないラベルを出す組（needs）を先に、次に記録の無い（窓の外を含む）組、次に窓の中でいちばん古い組から選ぶ。

    1 回の実行は 1 つの Kotlin の版しか回せないので、いちばん先の組の版に決め、同じ版の中で次に古い組を足す（合計 count 区画）。
    記録の無い組どうし・同じ時刻の組どうしは、区画の小さい順、版は一覧の順。
    """
    order = {v: i for i, v in enumerate(versions)}
    needs = needs or {}
    ranked = []
    for v in versions:
        have = latest_by_shard(coverage / v, window_hours, now_h)
        needed = [s for s in needs.get(v, []) if 0 <= s < shards]
        for s in range(shards):
            # needs の先頭ほど優先（needs に無い組は同じ重さ 1 で、記録の古さ以下の順に並ぶ）
            priority = (0, needed.index(s)) if s in needed else (1, 0)
            ranked.append((priority, have.get(s, -1), s, order[v], v))
    ranked.sort()
    if not ranked:
        return []
    version = ranked[0][4]
    picked = [s for _, _, s, _, v in ranked if v == version][:count]
    return [(version, picked)]


def migrate(coverage: Path) -> list:
    """古い名前（<yyyyMMdd><区画>）の記録を `<yyyyMMdd>00-s<区画>` に直す。

    古い名前は日付までしか分からないので、その日の 0 時として扱う（実際より古く見える側に倒す。窓から早めに外れるだけで、
    新しい記録と取り違えて「そろった」と数えることは無い）。直した名前の一覧を返す。
    """
    renamed = []
    if not coverage.is_dir():
        return renamed
    for vdir in sorted(p for p in coverage.iterdir() if p.is_dir()):
        for d in sorted(vdir.iterdir()):
            m = LEGACY.match(d.name)
            if not (m and d.is_dir()):
                continue
            new = vdir / f"{m.group(1)}00-s{m.group(2)}"
            if new.exists():
                # 同じ組に直した記録がある（2 回直した）。tsv を足して古い名前を消す
                for f in d.iterdir():
                    f.replace(new / f.name)
                d.rmdir()
            else:
                d.rename(new)
            renamed.append(f"{vdir.name}/{d.name} -> {new.name}")
    return renamed


def prune(coverage: Path, window_hours: int, now_h: int) -> list:
    """消した記録の一覧。(1) 同じ（版, 区画）のもっと新しい記録がある、(2) 窓の端から PRUNE_MARGIN_HOURS より古い。

    1 つの記録が複数の区画を持つとき（`s03.14`）は、持つ区画すべてに新しい記録があるときだけ (1) で消す。
    """
    import shutil

    removed = []
    if not coverage.is_dir():
        return removed
    for vdir in sorted(p for p in coverage.iterdir() if p.is_dir()):
        recs = records(vdir)
        newest = {}
        for h, shards, _ in recs:
            for s in shards:
                newest[s] = max(newest.get(s, h), h)
        for h, shards, d in recs:
            too_old = now_h - h >= window_hours + PRUNE_MARGIN_HOURS
            superseded = all(newest[s] > h for s in shards)
            if too_old or superseded:
                shutil.rmtree(d)
                removed.append(f"{vdir.name}/{d.name}")
        # 新しい名前でも古い名前でもないもの（空のディレクトリなど）は触らない
    return removed


def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("coverage", type=Path)
    ap.add_argument("--shards", type=int, default=24)
    ap.add_argument("--window-hours", type=int, default=None, help="数える窓（時間）。既定は 版の数 × 24（XD-11 の窓と同じ）")
    ap.add_argument(
        "--margin-hours",
        type=int,
        default=0,
        help="窓をこの時間だけ狭めて数える（「そろった」と判定してから XD-11 が数えるまでに時が進んでも、窓の端の記録を当てにしない）",
    )
    ap.add_argument("--versions", nargs="*")
    ap.add_argument("--count", type=int, default=1, help="--next で選ぶ区画の数（同じ版の中で）")
    ap.add_argument("--next", action="store_true", help="次に回す「<版> <区画>[,<区画>]」を 1 行で出す")
    ap.add_argument("--migrate", action="store_true", help="古い名前の記録を新しい名前に直す")
    ap.add_argument("--prune", action="store_true", help="置き換わった記録と古すぎる記録を消す")
    ap.add_argument(
        "--require-needs",
        action="store_true",
        help=f"一巡の判定で、足りないラベルの記録（{NEEDS_FILE}）が無い・空でないときも未完とする",
    )
    args = ap.parse_args(argv)
    if args.migrate:
        for line in migrate(args.coverage):
            print(f"直した: {line}")
        return 0
    versions = args.versions or full_versions(Path(__file__).resolve().parents[2])
    window = (args.window_hours or len(versions) * 24) - args.margin_hours
    now_h = now_hour_index()
    if args.prune:
        for line in prune(args.coverage, window, now_h):
            print(f"消した: {line}")
        return 0
    if args.next:
        needs = read_needs(args.coverage)
        for version, shards in pick_next(args.coverage, versions, args.shards, window, now_h, args.count, needs):
            print(f"{version} {','.join(str(s) for s in shards)}")
        return 0
    complete, lines = report(
        args.coverage, versions, args.shards, window, now_h, read_needs(args.coverage), require_needs=args.require_needs
    )
    print("\n".join(lines))
    print("complete" if complete else "incomplete")
    return 0


if __name__ == "__main__":
    sys.exit(main())
