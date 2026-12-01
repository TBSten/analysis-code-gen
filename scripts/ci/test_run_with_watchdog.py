#!/usr/bin/env python3
"""run_with_watchdog.py の自己テスト。python3 scripts/ci/test_run_with_watchdog.py"""
import subprocess
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import run_with_watchdog as w  # noqa: E402

SCRIPT = str(HERE / "run_with_watchdog.py")


class RunningTestsTest(unittest.TestCase):
    def test_started_without_end_is_kept(self):
        t = w.RunningTests()
        t.feed("FooTest > [A-01] ok STARTED\n", now=10.0)
        t.feed("FooTest > [A-01] ok PASSED\n", now=11.0)
        t.feed("FooTest > [A-02] stuck STARTED\n", now=12.0)
        t.feed("FooTest > [A-03] boom STARTED\n", now=13.0)
        t.feed("FooTest > [A-03] boom FAILED\n", now=14.0)
        t.feed("unrelated line\n")
        self.assertEqual(t.snapshot(now=100.0), [("FooTest > [A-02] stuck", 88.0)])


class MainTest(unittest.TestCase):
    def run_cmd(self, limit, *cmd):
        return subprocess.run([sys.executable, SCRIPT, str(limit), "--", *cmd], capture_output=True, text=True, timeout=60)

    def test_passes_through_exit_code_and_output(self):
        r = self.run_cmd(30, sys.executable, "-c", "print('hello'); raise SystemExit(3)")
        self.assertEqual(r.returncode, 3)
        self.assertIn("hello", r.stdout)

    def test_hang_is_reported_and_killed(self):
        code = "import time; print('Foo > [Z-9] hang STARTED', flush=True); time.sleep(600)"
        r = self.run_cmd(2, sys.executable, "-c", code)
        self.assertEqual(r.returncode, w.TIMEOUT_EXIT_CODE)
        self.assertIn("Foo > [Z-9] hang", r.stdout)
        self.assertIn("STARTED のまま終わっていないテスト", r.stdout)


if __name__ == "__main__":
    unittest.main()
