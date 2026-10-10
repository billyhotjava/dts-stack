#!/usr/bin/env bash
# docker-compose.legacy.yml is rendered by docker-compose 1.29 (v1) on legacy hosts, for
# example by bin/dts-upgrade-lite. v1 ends a ${...} reference at the first "}", so a nested
# default (${A:-${B:-x}}) or a default containing braces ({service}.{table}) silently yields
# a corrupted value: a trailing "}" on a password, a literal "${B:-" token shared by both
# sides, a garbled pattern. Every reference must therefore be a single level.
set -euo pipefail

REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"

python3 - "${REPO_ROOT}/docker-compose.legacy.yml" <<'PY'
import re
import sys

path = sys.argv[1]
reference = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*(?::?[-?+=][^${}]*)?$")
errors = []

with open(path, encoding="utf-8") as handle:
    for lineno, line in enumerate(handle, 1):
        if line.lstrip().startswith("#"):
            continue
        pos = 0
        while True:
            pos = line.find("$", pos)
            if pos < 0:
                break
            if line.startswith("$$", pos):
                pos += 2
                continue
            if line.startswith("${", pos):
                end = line.find("}", pos)
                braced = line[pos + 2 : end] if end >= 0 else line[pos + 2 :]
                if end < 0 or not reference.match(braced):
                    errors.append(f"{path}:{lineno}: v1-unsafe reference ${{{braced}}}: {line.strip()}")
                pos = end + 1 if end >= 0 else len(line)
                continue
            pos += 1

if errors:
    raise SystemExit("\n".join(errors))
print("PASS: docker-compose.legacy.yml uses only single-level ${VAR[:-default]} references")
PY
