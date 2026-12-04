#!/usr/bin/env python3
"""./gradlew を流す workflow の job が、Maven Central のミラーの init script を置いているか調べる（ADR-136）。

  python3 scripts/ci/check_workflow_mirror.py            # .github/workflows/*.yml を調べる。足りない job があれば exit 1

-P の acg.mavenMirror は外側の build の取得元（settings の mavenCentral()）に届かない。init script を
~/.gradle/init.d に置かないと、外側の Gradle が repo.maven.apache.org の 429 で落ちる（nightly の linux、2026-12-03）。
新しい workflow や job を足したとき、置き忘れをここで落とす。
"""

from __future__ import annotations

import sys
from pathlib import Path

import yaml

INIT = "acg-maven-mirror.init.gradle"


def missing_jobs(workflow: dict) -> list[str]:
    """./gradlew を呼ぶのに init script を置いていない job の名前。workflow か job の env に ACG_MAVEN_MIRROR が無い場合も含める。"""
    wf_env = workflow.get("env") or {}
    out = []
    for name, job in (workflow.get("jobs") or {}).items():
        steps = job.get("steps") or []
        runs = "\n".join(str(s.get("run", "")) for s in steps)
        if "gradlew" not in runs:
            continue
        has_copy = INIT in runs and "init.d" in runs
        job_env = job.get("env") or {}
        step_env = any("ACG_MAVEN_MIRROR" in (s.get("env") or {}) for s in steps)
        has_env = "ACG_MAVEN_MIRROR" in wf_env or "ACG_MAVEN_MIRROR" in job_env or step_env
        if not (has_copy and has_env):
            out.append(name)
    return out


def check(root: Path) -> list[str]:
    problems = []
    for path in sorted((root / ".github" / "workflows").glob("*.yml")):
        for job in missing_jobs(yaml.safe_load(path.read_text(encoding="utf-8"))):
            problems.append(f"{path.name}: job `{job}` が ./gradlew を流すのにミラーの init script（{INIT}）と ACG_MAVEN_MIRROR が無い")
    return problems


def main() -> int:
    problems = check(Path(__file__).resolve().parents[2])
    for p in problems:
        print(p)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
