#!/usr/bin/env python3
"""test_durations.py の自己テスト。python3 scripts/ci/test_test_durations.py"""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import test_durations as d  # noqa: E402

XML = """<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="a.b.FooTest" tests="2" skipped="1" failures="0" errors="0" time="120.5">
  <testcase name="[X-01] 遅い" classname="a.b.FooTest" time="100.0"/>
  <testcase name="[X-02] 速い" classname="a.b.FooTest" time="0.5"/>
</testsuite>
"""


class DurationsTest(unittest.TestCase):
    def test_collect_and_render(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            results = root / "e2e-tests" / "build" / "test-results" / "test"
            results.mkdir(parents=True)
            (results / "TEST-a.b.FooTest.xml").write_text(XML, encoding="utf-8")
            (results / "broken.xml").write_text("<testsuite", encoding="utf-8")
            rows = d.collect(root)
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["module"], "e2e-tests")
            self.assertEqual(rows[0]["skipped"], 1)
            text = d.render(rows, 5)
            self.assertIn("e2e-tests", text)
            self.assertIn("FooTest", text)
            self.assertIn("[X-01] 遅い", text)

    def test_empty(self):
        self.assertIn("見つからなかった", d.render([], 5))


if __name__ == "__main__":
    unittest.main()
