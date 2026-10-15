#!/usr/bin/env bash
# Guards Sprint-105 F8-T05: every dts-platform test is compiled unless it is an explicit, owned exemption.
# The old 440-line testIncludes allowlist hid ~200 test classes from the compiler; this test keeps that from coming back.
set -euo pipefail
REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
POM="${REPO_ROOT}/source/dts-platform/pom.xml"
TEST_ROOT="${REPO_ROOT}/source/dts-platform/src/test/java"
EXEMPTIONS="${REPO_ROOT}/source/dts-platform/src/test/test-compile-exemptions.txt"
python3 -I - "${POM}" "${TEST_ROOT}" "${EXEMPTIONS}" <<'PY'
import re
import sys
from pathlib import Path

pom, test_root, exemptions = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
text = pom.read_text(encoding="utf-8")
# The dts-platform module declares maven-compiler-plugin with testIncludes/testExcludes.
includes = re.findall(r"<testInclude>([^<]+)</testInclude>", text)
excludes = [value.strip() for value in re.findall(r"<testExclude>([^<]+)</testExclude>", text)]
errors = []
if includes != ["**/*.java"]:
    errors.append("testIncludes must be exactly **/*.java (found %d patterns); exclude individual tests instead" % len(includes))
listed = {}
for number, line in enumerate(exemptions.read_text(encoding="utf-8").splitlines(), 1):
    if not line.strip() or line.lstrip().startswith("#"):
        continue
    parts = [part.strip() for part in line.split("|")]
    if len(parts) != 3 or not all(parts):
        errors.append("%s:%d needs '<path> | <reason> | <owner>'" % (exemptions.name, number))
        continue
    if parts[0] in listed:
        errors.append("%s:%d duplicates %s" % (exemptions.name, number, parts[0]))
        continue
    listed[parts[0]] = parts[1]


def resolve(path):
    if any(char in path for char in "*?["):
        return sorted(test_root.glob(path.lstrip("/")))
    candidate = test_root / path
    return [candidate] if candidate.is_file() else []


for path in excludes:
    if path not in listed:
        errors.append("testExclude %s is not in %s" % (path, exemptions.name))
    if not resolve(path):
        errors.append("testExclude %s matches no file; remove the exemption" % path)
for path in listed:
    if path not in excludes:
        errors.append("%s lists %s but pom.xml does not exclude it; remove the line" % (exemptions.name, path))
if errors:
    print("\n".join(errors))
    sys.exit(1)
print("dts-platform test compilation: all tests compiled except %d owned exemptions" % len(excludes))
PY
