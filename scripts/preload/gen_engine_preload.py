#!/usr/bin/env python3
"""エンジンの ClassLoader に先読みさせるクラスの一覧を作る（ADR-144）。

使い方:
  1. daemon を `-Xlog:class+load:file=<log>` 付きで起動し、F-JVM などで cold build を 1 回流す
  2. エンジンのクラスパス（gradle-worker.jar を除く、`:` 区切り）を 1 行のファイルに書く
  3. python3 scripts/preload/gen_engine_preload.py --log <log> --classpath <cp-file> --out <resource>

ログの `source: file:<jar>` がクラスパスの jar（ファイル名で照合）を指すクラスだけを、読まれた順に 1 行 1 クラスで書く。
"""
import argparse
import os
import sys


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--log", required=True)
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--out", required=True)
    args = parser.parse_args()

    # ⭐️ 取得先（Gradle user home）が環境ごとに違うので、jar はファイル名で照合する
    with open(args.classpath, encoding="utf-8") as f:
        jars = {os.path.basename(p) for p in f.read().strip().split(":") if p.endswith(".jar")}
    jars.discard("gradle-worker.jar")

    seen: set[str] = set()
    names: list[str] = []
    with open(args.log, encoding="utf-8", errors="replace") as f:
        for line in f:
            name, sep, rest = line.partition(" source: file:")
            if not sep:
                continue
            if os.path.basename(rest.strip()) in jars and name not in seen:
                seen.add(name)
                names.append(name)

    with open(args.out, "w", encoding="utf-8") as f:
        f.write("\n".join(names) + "\n")
    print(f"{len(names)} classes -> {args.out}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
