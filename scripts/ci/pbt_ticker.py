#!/usr/bin/env python3
"""毎時 PBT を毎時 :30（UTC）に自分で起こす ticker（ADR-152）。

GitHub の schedule（cron）は間引かれ、毎時 PBT は 1 日 3〜4 回しか動かない。回数を稼いでいた Claude の定期タスク
（workflow_dispatch、JST 03〜08 時は止まる）に頼らず、GitHub 上の job が自分で起こし続ける。

  pbt_ticker.py --workflow pbt-hourly.yml --ticker pbt-hourly-ticker.yml

1. 始めに 1 回、直近 45 分に実行が無ければ pbt-hourly を dispatch する（連鎖が途切れたあとの穴埋め）
2. 以後、毎時 :30（UTC）に同じ確認をして起こす。直近 45 分に実行があれば（schedule・Claude の定期タスクの dispatch でも）飛ばす
3. 始めから --hours 時間たつ前の最後の :30 まで待ったら、次の ticker を dispatch して終わる（job の上限 6 時間の手前）

毎日 1 回の workflow（Bench）も任せられる（ADR-184）。GitHub の schedule が 5〜15 時間遅れて起きる日が続き、06:30 JST の Bench が
その日の夕方になるため、--daily で「この UTC の時台の :30 に、直近 --daily-window 時間に実行が無ければ起こす」を足す。

  pbt_ticker.py ... --daily bench.yml --daily-hours 21,22,23 --daily-window 20 --daily-ignore-title "絞り込み|保留なし"
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from datetime import datetime, timedelta, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import schedule_gate  # noqa: E402

RECENT_MINUTES = 45


def next_tick(now: datetime, minute: int = 30) -> datetime:
    """now より後で最初の「毎時 [minute] 分 00 秒」。"""
    t = now.replace(minute=minute, second=0, microsecond=0)
    if t <= now:
        t += timedelta(hours=1)
    return t


def due(runs: list[dict], now: datetime, recent_minutes: int = RECENT_MINUTES) -> bool:
    """起こすべきか。cancelled でない schedule / dispatch の実行が直近 [recent_minutes] 分に無ければ True。"""
    return schedule_gate.should_skip(runs, 0, now, recent_minutes / 60) is None


def ticks(start: datetime, hours: float, minute: int = 30) -> list[datetime]:
    """start から [hours] 時間以内の「毎時 [minute] 分」を順に並べる。"""
    end = start + timedelta(hours=hours)
    out = []
    t = next_tick(start, minute)
    while t <= end:
        out.append(t)
        t += timedelta(hours=1)
    return out


def gh(*args: str) -> str:
    return subprocess.run(["gh", *args], check=True, capture_output=True, text=True).stdout


def recent_runs(repo: str, workflow: str) -> list[dict]:
    return json.loads(gh("api", f"repos/{repo}/actions/workflows/{workflow}/runs?per_page=30"))["workflow_runs"]


def dispatch(repo: str, workflow: str, ref: str, attempts: int = 3) -> bool:
    for i in range(1, attempts + 1):
        try:
            gh("api", "-X", "POST", f"repos/{repo}/actions/workflows/{workflow}/dispatches", "-f", f"ref={ref}")
            return True
        except subprocess.CalledProcessError as e:
            print(f"dispatch {workflow} 失敗（{i}/{attempts}）: {e.stderr.strip()}", flush=True)
            time.sleep(i * 10)
    return False


def due_daily(runs: list[dict], now: datetime, hours_utc: list[int], window_hours: float, ignore_title: str | None = None) -> bool:
    """毎日 1 回の workflow を起こすべきか。now（UTC）の時が hours_utc に入っていて、直近 window_hours 時間に実行が無ければ True。

    ignore_title に合う表示名の実行（Bench の絞り込み・保留なし）は「済んだ」に数えない。schedule_gate と同じ数え方。
    """
    if now.hour not in hours_utc:
        return False
    return schedule_gate.should_skip(runs, 0, now, window_hours, ignore_title) is None


def kick(repo: str, workflow: str, ref: str, daily: dict | None = None) -> None:
    """daily があれば（hours_utc・window・ignore_title）、毎日 1 回の workflow として確認する。無ければ毎時 PBT の確認。"""
    now = datetime.now(timezone.utc)
    try:
        runs = recent_runs(repo, workflow)
    except subprocess.CalledProcessError as e:
        # 一覧が取れないときも、起こさないよりは起こしたほうがよい（gate と concurrency が 2 度流しを防ぐ）
        print(f"実行の一覧を取れなかった（{e.stderr.strip()}）。確認せずに起こす", flush=True)
        runs = []
    if daily is not None:
        if not due_daily(runs, now, daily["hours_utc"], daily["window"], daily["ignore_title"]):
            print(f"{now:%H:%M} {workflow} は今の時台ではない、または直近 {daily['window']} 時間に実行がある。飛ばす", flush=True)
            return
    elif not due(runs, now):
        print(f"{now:%H:%M} 直近 {RECENT_MINUTES} 分に {workflow} の実行がある。飛ばす", flush=True)
        return
    print(f"{now:%H:%M} {workflow} を起こす", flush=True)
    if not dispatch(repo, workflow, ref):
        print(f"::warning::{workflow} を起こせなかった。次の :30 にやり直す", flush=True)


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--workflow", required=True, help="起こす workflow のファイル名（pbt-hourly.yml）")
    p.add_argument("--ticker", required=True, help="この ticker 自身のファイル名。終わるとき次の自分を起こす")
    p.add_argument("--hours", type=float, default=5.0, help="この job が生きる時間（上限 6 時間の手前）")
    p.add_argument("--minute", type=int, default=30)
    p.add_argument("--ref", default="main")
    p.add_argument("--daily", help="毎日 1 回起こす workflow のファイル名（bench.yml）。毎時 PBT と同じ :30 に確認する")
    p.add_argument("--daily-hours", default="21,22,23", help="--daily を起こしてよい UTC の時（カンマ区切り）。21〜23 時 = JST 06:30〜08:30")
    p.add_argument("--daily-window", type=float, default=20.0, help="直近これだけの時間に実行があれば飛ばす（bench.yml の gate と同じ 20）")
    p.add_argument("--daily-ignore-title", help="この正規表現に合う表示名の実行は「済んだ」に数えない")
    args = p.parse_args(argv)
    repo = os.environ["GITHUB_REPOSITORY"]
    daily = None
    if args.daily:
        daily = {"hours_utc": [int(x) for x in args.daily_hours.split(",")], "window": args.daily_window, "ignore_title": args.daily_ignore_title}

    def kick_all() -> None:
        kick(repo, args.workflow, args.ref)
        if args.daily:
            kick(repo, args.daily, args.ref, daily)

    start = datetime.now(timezone.utc)
    kick_all()
    for t in ticks(start, args.hours, args.minute):
        wait = (t - datetime.now(timezone.utc)).total_seconds()
        if wait > 0:
            print(f"{t:%H:%M} まで {wait / 60:.0f} 分待つ", flush=True)
            time.sleep(wait)
        kick_all()
    print("次の ticker を起こして終わる", flush=True)
    if not dispatch(repo, args.ticker, args.ref):
        print("::error::次の ticker を起こせなかった。schedule の再起動（毎時 :50）を待つ", flush=True)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
