#!/usr/bin/env python3
"""pbt_ticker.py の自己テスト。python3 scripts/ci/test_pbt_ticker.py"""
import sys
import unittest
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pbt_ticker as t  # noqa: E402


def utc(h, m, s=0, d=6):
    return datetime(2026, 12, d, h, m, s, tzinfo=timezone.utc)


def run(i, event, created, conclusion="success"):
    return {"id": i, "event": event, "created_at": created, "conclusion": conclusion, "display_title": "PBT hourly"}


class NextTickTest(unittest.TestCase):
    def test_before_the_minute(self):
        self.assertEqual(t.next_tick(utc(1, 10)), utc(1, 30))

    def test_after_the_minute(self):
        self.assertEqual(t.next_tick(utc(1, 31)), utc(2, 30))

    def test_exactly_on_the_minute_goes_to_the_next_hour(self):
        self.assertEqual(t.next_tick(utc(1, 30)), utc(2, 30))

    def test_across_midnight(self):
        self.assertEqual(t.next_tick(utc(23, 45)), utc(0, 30, d=7))


class TicksTest(unittest.TestCase):
    def test_five_hours_from_just_after_a_tick(self):
        xs = t.ticks(utc(18, 31), 5.0)
        self.assertEqual([x.strftime("%H:%M") for x in xs], ["19:30", "20:30", "21:30", "22:30", "23:30"])

    def test_the_last_tick_stays_inside_the_window(self):
        xs = t.ticks(utc(18, 29), 5.0)
        self.assertEqual([x.strftime("%H:%M") for x in xs], ["18:30", "19:30", "20:30", "21:30", "22:30"])


class DueTest(unittest.TestCase):
    def test_due_when_nothing_recent(self):
        runs = [run(1, "schedule", "2026-12-06T00:06:00Z")]
        self.assertTrue(t.due(runs, utc(1, 30)))

    def test_not_due_when_dispatched_recently(self):
        runs = [run(1, "workflow_dispatch", "2026-12-06T01:00:00Z")]
        self.assertFalse(t.due(runs, utc(1, 30)))

    def test_cancelled_does_not_count(self):
        runs = [run(1, "workflow_dispatch", "2026-12-06T01:20:00Z", "cancelled")]
        self.assertTrue(t.due(runs, utc(1, 30)))

    def test_in_progress_counts(self):
        runs = [run(1, "workflow_dispatch", "2026-12-06T00:50:00Z", None)]
        self.assertFalse(t.due(runs, utc(1, 30)))

    def test_an_hour_old_run_does_not_block(self):
        runs = [run(1, "workflow_dispatch", "2026-12-06T00:30:00Z")]
        self.assertTrue(t.due(runs, utc(1, 30)))


def bench_run(i, event, created, title="Bench", conclusion="success"):
    return {"id": i, "event": event, "created_at": created, "conclusion": conclusion, "display_title": title}


class DueDailyTest(unittest.TestCase):
    H = [21, 22, 23]
    IGN = "絞り込み|保留なし"

    def test_not_due_outside_the_hours(self):
        self.assertFalse(t.due_daily([], utc(12, 30), self.H, 20, self.IGN))

    def test_due_in_the_hours_when_nothing_ran(self):
        self.assertTrue(t.due_daily([], utc(21, 30), self.H, 20, self.IGN))

    def test_not_due_when_a_full_run_is_within_the_window(self):
        runs = [bench_run(1, "workflow_dispatch", "2026-12-06T04:12:00Z")]
        self.assertFalse(t.due_daily(runs, utc(21, 30), self.H, 20, self.IGN))

    def test_due_when_the_last_full_run_is_older_than_the_window(self):
        runs = [bench_run(1, "schedule", "2026-12-05T11:24:00Z")]
        self.assertTrue(t.due_daily(runs, utc(21, 30), self.H, 20, self.IGN))

    def test_filtered_and_no_pending_runs_do_not_count(self):
        runs = [
            bench_run(1, "workflow_dispatch", "2026-12-06T20:00:00Z", "Bench（絞り込み: PERF-05）"),
            bench_run(2, "workflow_dispatch", "2026-12-06T20:30:00Z", "Bench（保留なし）"),
        ]
        self.assertTrue(t.due_daily(runs, utc(21, 30), self.H, 20, self.IGN))

    def test_cancelled_does_not_count(self):
        runs = [bench_run(1, "workflow_dispatch", "2026-12-06T20:00:00Z", conclusion="cancelled")]
        self.assertTrue(t.due_daily(runs, utc(21, 30), self.H, 20, self.IGN))


if __name__ == "__main__":
    unittest.main()
