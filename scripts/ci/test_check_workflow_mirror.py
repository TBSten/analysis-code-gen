#!/usr/bin/env python3
"""check_workflow_mirror.py の自己テスト。python3 scripts/ci/test_check_workflow_mirror.py"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_workflow_mirror as c  # noqa: E402

COPY = 'cp gradle/init/acg-maven-mirror.init.gradle "$HOME/.gradle/init.d/"'


class MirrorCheckTest(unittest.TestCase):
    def test_ok_with_copy_and_env(self):
        wf = {"env": {"ACG_MAVEN_MIRROR": "x"}, "jobs": {"a": {"steps": [{"run": COPY}, {"run": "./gradlew build"}]}}}
        self.assertEqual(c.missing_jobs(wf), [])

    def test_missing_copy(self):
        wf = {"env": {"ACG_MAVEN_MIRROR": "x"}, "jobs": {"a": {"steps": [{"run": "./gradlew build"}]}}}
        self.assertEqual(c.missing_jobs(wf), ["a"])

    def test_missing_env(self):
        wf = {"jobs": {"a": {"steps": [{"run": COPY + "\n./gradlew build"}]}}}
        self.assertEqual(c.missing_jobs(wf), ["a"])

    def test_step_env_counts(self):
        wf = {"jobs": {"a": {"steps": [{"run": COPY}, {"env": {"ACG_MAVEN_MIRROR": "x"}, "run": "./gradlew build"}]}}}
        self.assertEqual(c.missing_jobs(wf), [])

    def test_job_without_gradle_is_ignored(self):
        self.assertEqual(c.missing_jobs({"jobs": {"a": {"steps": [{"run": "echo hi"}]}}}), [])

    def test_repository_workflows_pass(self):
        self.assertEqual(c.check(Path(__file__).resolve().parents[2]), [])


if __name__ == "__main__":
    unittest.main()
