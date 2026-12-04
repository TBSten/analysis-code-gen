#!/usr/bin/env python3
"""coverage_cycle.py の自己テスト。python3 scripts/ci/test_coverage_cycle.py"""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import coverage_cycle as c  # noqa: E402


def record(root: Path, version: str, stamp: str, with_tsv: bool = True) -> None:
    d = root / version / stamp
    d.mkdir(parents=True)
    if with_tsv:
        (d / "XD-04.tsv").write_text("pattern:A\t1\n")


class CycleTest(unittest.TestCase):
    def test_complete_when_every_version_has_all_hours(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for v in ("2.4.0", "2.4.21"):
                for h in range(24):
                    record(root, v, f"20261201{h:02d}")
            complete, _ = c.report(root, ["2.4.0", "2.4.21"], 24)
            self.assertTrue(complete)

    def test_incomplete_reports_remaining(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for h in range(24):
                record(root, "2.4.0", f"20261201{h:02d}")
            for h in range(20):
                record(root, "2.4.21", f"20261201{h:02d}")
            complete, lines = c.report(root, ["2.4.0", "2.4.21"], 24)
            self.assertFalse(complete)
            self.assertIn("2.4.21: あと 4 区画（20/24）", lines)

    def test_same_hour_on_another_day_counts_once(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            record(root, "2.4.0", "2026120105")
            record(root, "2.4.0", "2026120205")
            self.assertEqual(c.covered_hours(root / "2.4.0"), {5})

    def test_directory_without_tsv_is_not_counted(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            record(root, "2.4.0", "2026120105", with_tsv=False)
            self.assertEqual(c.covered_hours(root / "2.4.0"), set())

    def test_missing_version_directory_is_incomplete(self):
        with tempfile.TemporaryDirectory() as t:
            complete, lines = c.report(Path(t), ["2.4.0"], 24)
            self.assertFalse(complete)
            self.assertIn("2.4.0: あと 24 区画（0/24）", lines)

    def test_next_missing_picks_lowest_hour_then_version_order(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            record(root, "2.4.0", "2026120100")
            self.assertEqual(c.next_missing(root, ["2.4.0", "2.4.21"], 24), ("2.4.21", 0))
            record(root, "2.4.21", "2026120100")
            self.assertEqual(c.next_missing(root, ["2.4.0", "2.4.21"], 24), ("2.4.0", 1))

    def test_next_missing_is_none_when_complete(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for h in range(24):
                record(root, "2.4.0", f"20261201{h:02d}")
            self.assertIsNone(c.next_missing(root, ["2.4.0"], 24))


if __name__ == "__main__":
    unittest.main()
