#!/usr/bin/env python3
"""コマンドを持ち時間つきで流し、止まったら「どのテストで止まったか」を出して後始末する（ACG-86、ADR-118）。

e2e の job が 45 分で取り消され、ログも残らず、どのケースが止まったか分からなかった。
- 取り消された job は、ログが後から取れない。step の timeout-minutes も効かなかった（Gradle のデーモン・テストの JVM が標準出力を握ったまま残る）。
- ログに「どのテストが始まったか」が出ていなかった（CI では acg.tests が started を出すようにした）。
- 実際の原因は Maven Central の 429 が続いたことで、止まってはいなかった（ADR-118）。このスクリプトは、次に何かが止まったときに場所を残すためのもの。

やること:
  1. コマンドを新しいセッションで起動し、標準出力を読みながらそのまま出す。
     Gradle のテストログ（`... > テスト名 STARTED / PASSED / FAILED / SKIPPED`）から、始まったのに終わっていないテストを覚える
  2. 持ち時間を超えたら、止まっているテスト・プロセスの一覧・全 Java プロセスのスレッドダンプを出す
  3. プロセスグループと残った Java プロセスを kill して 124 で終わる（後ろの always() の step が動けるようにする）
  空きメモリ（MemAvailable）が 200 MB を切った状態が 15 秒続いたときも、同じ報告をして kill する（メモリ不足で VM ごと固まるより、原因が残る失敗のほうがよい）。
  環境変数 ACG_MEM_LOG にメモリの記録（scripts/ci/mem_monitor.py の出力）のパスがあれば、その末尾も出す

使い方:
  python3 scripts/ci/run_with_watchdog.py <持ち時間（秒）> -- <コマンド> [引数...]
"""
from __future__ import annotations

import os
import re
import signal
import subprocess
import sys
import threading
import time

TIMEOUT_EXIT_CODE = 124
LOW_MEMORY_MB = 200
LOW_MEMORY_POLLS = 3  # 5 秒ごとに見て、続けて 3 回（15 秒）
# Gradle の `Class > テスト名 STARTED`。コンテナ（FreeSpec の入れ子）も 1 行ずつ出る
_EVENT = re.compile(r"^(?P<name>.+?) (?P<event>STARTED|PASSED|FAILED|SKIPPED)\s*$")


class RunningTests:
    """STARTED のまま終わっていないテスト名を、始まった順に覚える。"""

    def __init__(self) -> None:
        self._open: dict[str, float] = {}
        self._lock = threading.Lock()

    def feed(self, line: str, now: float | None = None) -> None:
        m = _EVENT.match(line.rstrip("\n"))
        if not m:
            return
        with self._lock:
            if m["event"] == "STARTED":
                self._open[m["name"]] = now if now is not None else time.monotonic()
            else:
                self._open.pop(m["name"], None)

    def snapshot(self, now: float | None = None) -> list[tuple[str, float]]:
        now = now if now is not None else time.monotonic()
        with self._lock:
            return [(name, now - started) for name, started in self._open.items()]


def _run(cmd: list[str], timeout: float) -> list[str]:
    return subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, errors="replace").stdout.splitlines()


def dump_processes() -> None:
    """プロセスの一覧と、全 Java プロセスのスレッドダンプを出す。"""
    print("::group::止まったときのプロセス一覧", flush=True)
    try:
        print("\n".join(_run(["ps", "-eo", "pid,ppid,etimes,rss,args", "--sort=-rss"], 30)[:40]), flush=True)
    except Exception as e:  # noqa: BLE001 - 診断なので失敗しても続ける
        print(f"ps に失敗: {e}", flush=True)
    print("::endgroup::", flush=True)
    try:
        pids = [int(p) for p in _run(["pgrep", "-x", "java"], 10)]
    except Exception:  # noqa: BLE001
        pids = []
    for pid in pids:
        print(f"::group::スレッドダンプ pid={pid}", flush=True)
        try:
            out = _run(["jcmd", str(pid), "Thread.print"], 60)
            print("\n".join(out) if out else "(空。jcmd が付けなかった)", flush=True)
        except Exception as e:  # noqa: BLE001
            print(f"jcmd に失敗: {e}", flush=True)
        print("::endgroup::", flush=True)


def mem_available_mb() -> int | None:
    try:
        with open("/proc/meminfo", encoding="utf-8") as f:
            for line in f:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) // 1024
    except OSError:
        pass
    return None


def print_mem_log_tail() -> None:
    path = os.environ.get("ACG_MEM_LOG")
    if not path:
        return
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            lines = f.read().splitlines()[-80:]
    except OSError:
        return
    print("::group::メモリの記録（末尾）", flush=True)
    print("\n".join(lines), flush=True)
    print("::endgroup::", flush=True)


def report_hang(tests: RunningTests, reason: str) -> None:
    print(f"::error::{reason}。止まったテストを出して終わらせる", flush=True)
    running = tests.snapshot()
    print("== STARTED のまま終わっていないテスト（始まった順。経過秒）", flush=True)
    for name, secs in sorted(running, key=lambda x: -x[1]):
        print(f"  {secs:7.0f}s  {name}", flush=True)
    if not running:
        print("  （無し。テストが始まる前か、テストのログが出ていない）", flush=True)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(f"## {reason}ので止めた\n\n止まっていたテスト（STARTED のまま）:\n\n")
            for name, secs in sorted(running, key=lambda x: -x[1])[:20]:
                f.write(f"- `{name}`（{secs:.0f} 秒）\n")
            f.write("\n")
    print_mem_log_tail()
    dump_processes()


def kill_all(proc: subprocess.Popen) -> None:
    try:
        os.killpg(proc.pid, signal.SIGKILL)
    except (ProcessLookupError, PermissionError):
        pass
    # Gradle のデーモンは別のセッションで動くので、グループの kill では止まらない。手元の Java を巻き込まないよう、使い捨ての CI ランナー（GITHUB_ACTIONS）だけで行う
    if os.environ.get("GITHUB_ACTIONS") == "true":
        subprocess.run(["pkill", "-9", "-x", "java"], check=False)


def main(argv: list[str]) -> int:
    if len(argv) < 4 or argv[2] != "--":
        print(__doc__, file=sys.stderr)
        return 2
    limit = float(argv[1])
    cmd = argv[3:]
    tests = RunningTests()
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, start_new_session=True, text=True, errors="replace", bufsize=1)

    def pump() -> None:
        assert proc.stdout is not None
        for line in proc.stdout:
            sys.stdout.write(line)
            sys.stdout.flush()
            tests.feed(line)

    reader = threading.Thread(target=pump, daemon=True)
    reader.start()
    deadline = time.monotonic() + limit
    low_memory_polls = 0
    while True:
        try:
            code = proc.wait(timeout=5)
            break
        except subprocess.TimeoutExpired:
            pass
        avail = mem_available_mb()
        low_memory_polls = low_memory_polls + 1 if avail is not None and avail < LOW_MEMORY_MB else 0
        if low_memory_polls >= LOW_MEMORY_POLLS:
            report_hang(tests, f"空きメモリが {avail} MB（{LOW_MEMORY_MB} MB 未満）の状態が続いた")
            kill_all(proc)
            return TIMEOUT_EXIT_CODE
        if time.monotonic() >= deadline:
            report_hang(tests, f"持ち時間 {limit:.0f} 秒を超えた")
            kill_all(proc)
            return TIMEOUT_EXIT_CODE
    # 子が終わっても、デーモンが出力を握ったままだと reader は終わらない。残りを少しだけ待つ
    reader.join(timeout=10)
    return code


if __name__ == "__main__":
    sys.exit(main(sys.argv))
