#!/usr/bin/env python3
"""coverage_cycle.py の自己テスト。python3 scripts/ci/test_coverage_cycle.py"""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import coverage_cycle as c  # noqa: E402

NOW = c.hour_index("2026120712")  # 2026-12-07 12:00 UTC
VERSIONS = ["2.4.0", "2.4.21"]


def stamp(hours_ago: int) -> str:
    t = c.dt.datetime.fromtimestamp((NOW - hours_ago) * 3600, tz=c.dt.timezone.utc)
    return t.strftime("%Y%m%d%H")


def record(root: Path, version: str, hours_ago: int, shards, with_tsv: bool = True) -> Path:
    shards = [shards] if isinstance(shards, int) else shards
    d = root / version / f"{stamp(hours_ago)}-s{'.'.join(f'{s:02d}' for s in shards)}"
    d.mkdir(parents=True)
    if with_tsv:
        (d / "XD-04.tsv").write_text("pattern:A\t1\n")
    return d


class CycleTest(unittest.TestCase):
    def test_complete_when_every_version_has_all_shards_in_window(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for v in VERSIONS:
                for s in range(24):
                    record(root, v, s, s)
            complete, _ = c.report(root, VERSIONS, 24, 120, NOW)
            self.assertTrue(complete)

    def test_record_outside_window_is_not_counted(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for s in range(24):
                record(root, "2.4.0", 119 if s == 0 else 1, s)
            self.assertTrue(c.report(root, ["2.4.0"], 24, 120, NOW)[0])
            self.assertFalse(c.report(root, ["2.4.0"], 24, 119, NOW)[0])  # 窓を 1 時間狭めると、119 時間前の記録は数えない
            with tempfile.TemporaryDirectory() as t2:
                root2 = Path(t2)
                for s in range(24):
                    record(root2, "2.4.0", 120 if s == 0 else 1, s)
                complete, lines = c.report(root2, ["2.4.0"], 24, 120, NOW)
                self.assertFalse(complete)
                self.assertIn("2.4.0: あと 1 区画（23/24）", lines)

    def test_one_record_can_cover_two_shards(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            record(root, "2.4.0", 1, [3, 14])
            self.assertEqual(c.latest_by_shard(root / "2.4.0", 120, NOW), {3: NOW - 1, 14: NOW - 1})

    def test_directory_without_tsv_and_unknown_names_are_not_counted(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            record(root, "2.4.0", 1, 5, with_tsv=False)
            (root / "2.4.0" / "2026120605").mkdir()
            (root / "2.4.0" / "2026120605" / "XD-04.tsv").write_text("pattern:A\t1\n")  # 古い名前は数えない
            self.assertEqual(c.latest_by_shard(root / "2.4.0", 120, NOW), {})

    def test_missing_version_directory_is_incomplete(self):
        with tempfile.TemporaryDirectory() as t:
            complete, lines = c.report(Path(t), ["2.4.0"], 24, 120, NOW)
            self.assertFalse(complete)
            self.assertIn("2.4.0: あと 24 区画（0/24）", lines)

    def test_next_picks_missing_first_lowest_shard_then_version_order(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            record(root, "2.4.0", 1, 0)
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 1), [("2.4.21", [0])])
            record(root, "2.4.21", 1, 0)
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 1), [("2.4.0", [1])])

    def test_next_two_shards_stay_in_one_version(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 2), [("2.4.0", [0, 1])])
            record(root, "2.4.0", 1, [0, 1])
            # 2.4.21 の区画 0 が先。同じ版（2.4.21）の区画 1 を足す
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 2), [("2.4.21", [0, 1])])

    def test_next_keeps_picking_the_oldest_when_complete(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for v in VERSIONS:
                for s in range(24):
                    record(root, v, 10 + s, s)
            # いちばん古いのは 33 時間前の区画 23。2 つ目は同じ版の次に古い区画 22
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 2), [("2.4.0", [23, 22])])

    def test_out_of_window_record_is_picked_before_in_window_ones(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for v in ["2.4.0"]:
                for s in range(24):
                    record(root, v, 130 if s == 7 else 5, s)
            self.assertEqual(c.pick_next(root, ["2.4.0"], 24, 120, NOW, 1), [("2.4.0", [7])])

    def test_needs_are_picked_first_in_their_order_and_complete_requires_empty_needs(self):
        # ADR-176: 区画の記録が 24 そろっても、足りないラベルがあれば未完。次はそのラベルを出せる区画から回す
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for v in VERSIONS:
                for s in range(24):
                    record(root, v, 10 + s, s)  # 区画 23 がいちばん古い
            needs = {"2.4.0": [], "2.4.21": [6, 2]}
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 2, needs), [("2.4.21", [6, 2])])
            # needs が 1 区画なら、2 つ目は同じ版でいちばん古い区画
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 2, {"2.4.0": [5]}), [("2.4.0", [5, 23])])
            # needs が無ければ今までどおり
            self.assertEqual(c.pick_next(root, VERSIONS, 24, 120, NOW, 2, None), [("2.4.0", [23, 22])])
            complete, lines = c.report(root, VERSIONS, 24, 120, NOW, needs)
            self.assertFalse(complete)
            self.assertTrue(any(l.startswith("2.4.21: 区画はそろったが、足りないラベルがある") for l in lines))
            self.assertIn("2.4.0: 一巡した（24/24）", lines)
            self.assertTrue(c.report(root, VERSIONS, 24, 120, NOW, {"2.4.0": [], "2.4.21": []}, require_needs=True)[0])

    def test_missing_needs_file_is_unknown_not_empty(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            for v in VERSIONS:
                for s in range(24):
                    record(root, v, 1, s)
            self.assertIsNone(c.read_needs(root))
            self.assertTrue(c.report(root, VERSIONS, 24, 120, NOW, None)[0])  # 記録だけで判定（今までどおり）
            self.assertFalse(c.report(root, VERSIONS, 24, 120, NOW, None, require_needs=True)[0])  # 毎時の job では未完にする
            (root / c.NEEDS_FILE).write_text('{"2.4.0":[6],"2.4.21":[]}\n')
            self.assertEqual(c.read_needs(root), {"2.4.0": [6], "2.4.21": []})
            # 記録のディレクトリではないファイルがあっても、記録の整理や名前の直しは壊れない
            self.assertEqual(c.migrate(root), [])
            self.assertEqual(c.prune(root, 120, NOW), [])
            self.assertTrue((root / c.NEEDS_FILE).is_file())

    def test_migrate_renames_old_names_to_midnight(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            old = root / "2.4.0" / "2026120614"  # 日付 20261206、区画 14
            old.mkdir(parents=True)
            (old / "XD-04.tsv").write_text("pattern:A\t1\n")
            (root / "2.4.0" / "2026120714-s03").mkdir()
            self.assertEqual(c.migrate(root), ["2.4.0/2026120614 -> 2026120600-s14"])
            self.assertTrue((root / "2.4.0" / "2026120600-s14" / "XD-04.tsv").is_file())
            self.assertEqual(c.migrate(root), [])  # 2 回目は何も直さない
            self.assertEqual(c.parse_record("2026120600-s14"), (c.hour_index("2026120600"), (14,)))

    def test_prune_removes_superseded_and_too_old(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t)
            old = record(root, "2.4.0", 50, 3)
            new = record(root, "2.4.0", 2, 3)
            pair_old = record(root, "2.4.0", 40, [4, 5])
            pair_new = record(root, "2.4.0", 3, [4])  # 5 には新しい記録が無いので pair_old は残る
            ancient = record(root, "2.4.0", 200, 9)
            removed = c.prune(root, 120, NOW)
            self.assertFalse(old.exists())
            self.assertTrue(new.exists())
            self.assertTrue(pair_old.exists())
            self.assertTrue(pair_new.exists())
            self.assertFalse(ancient.exists())
            self.assertEqual(len(removed), 2)


if __name__ == "__main__":
    unittest.main()
