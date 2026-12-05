#!/usr/bin/env python3
"""CI のメモリ・ディスクの推移を一定間隔で出す（ACG-86、ADR-118）。

e2e の job が 1 つ、ログも残さずに止まる。どの job も空きメモリが 1 GB を切る（最小 751 MB）ので、メモリ不足の疑いが強い。
誰が食っているかを分かるように、Java プロセスを役割（Gradle の daemon・Kotlin の daemon・テストの JVM など）に分けて RSS を足して出す。

使い方（バックグラウンドで）:
  python3 scripts/ci/mem_monitor.py [間隔の秒] > "$RUNNER_TEMP/mem.log" 2>&1 &
"""
from __future__ import annotations

import re
import shutil
import subprocess
import sys
import time

ROLES = [
    ("kotlin-daemon", re.compile(r"KotlinCompileDaemon")),
    ("gradle-daemon", re.compile(r"GradleDaemon")),
    ("test-worker", re.compile(r"GradleWorkerMain|worker\.org\.gradle")),
    ("gradle-wrapper", re.compile(r"GradleWrapperMain|gradle-launcher")),
]


def role(args: str) -> str:
    for name, pattern in ROLES:
        if pattern.search(args):
            return name
    return "java-other"


def anon_mb(pid: str) -> str:
    """RSS のうち匿名メモリ（ヒープ・Metaspace・malloc）の MB。残りはファイルの mmap（jar など）で、足りなければ OS が捨てられる。"""
    try:
        with open(f"/proc/{pid}/status", encoding="utf-8") as f:
            for line in f:
                if line.startswith("RssAnon:"):
                    return f"{int(line.split()[1]) // 1024}MB"
    except OSError:
        pass
    return "?"


def meminfo() -> dict[str, int]:
    out = {}
    with open("/proc/meminfo", encoding="utf-8") as f:
        for line in f:
            key, _, rest = line.partition(":")
            out[key] = int(rest.split()[0]) // 1024  # MB
    return out


def sample() -> str:
    m = meminfo()
    disk = shutil.disk_usage("/")
    head = (
        f"== {time.strftime('%H:%M:%S')} used={m['MemTotal'] - m['MemAvailable']}MB avail={m['MemAvailable']}MB "
        f"swap_used={m['SwapTotal'] - m['SwapFree']}MB disk_free={disk.free // 2**30}GB"
    )
    ps = subprocess.run(["ps", "-eo", "pid,etimes,rss,args", "--sort=-rss"], capture_output=True, text=True, errors="replace").stdout
    totals: dict[str, list[int]] = {}
    top = []
    for line in ps.splitlines()[1:]:
        parts = line.split(None, 3)
        if len(parts) < 4 or "java" not in parts[3].split()[0]:
            continue
        r = role(parts[3])
        rss = int(parts[2]) // 1024
        totals.setdefault(r, []).append(rss)
        if len(top) < 5:
            top.append(f"  {rss:6d}MB pid={parts[0]} age={parts[1]}s {r} anon={anon_mb(parts[0])}")
    roles = " ".join(f"{k}={sum(v)}MB/{len(v)}" for k, v in sorted(totals.items()))
    return "\n".join([head, f"  java: {roles}", *top])


def main() -> None:
    interval = float(sys.argv[1]) if len(sys.argv) > 1 else 30
    while True:
        try:
            print(sample(), flush=True)
        except Exception as e:  # noqa: BLE001 - 記録だけなので止めない
            print(f"== sample failed: {e}", flush=True)
        time.sleep(interval)


if __name__ == "__main__":
    main()
