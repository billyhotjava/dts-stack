"""Count platform test classes that the pom testIncludes allowlist never compiles."""
import re
import sys
from pathlib import Path

root = Path(sys.argv[1])
pom = (root / "source/dts-platform/pom.xml").read_text()
includes = re.findall(r"<testInclude>([^<]+)</testInclude>", pom)
excludes = re.findall(r"<testExclude>([^<]+)</testExclude>", pom)


def ant_to_regex(pattern):
    out = ""
    i = 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out += "(?:.*/)?"
            i += 3
        elif pattern.startswith("**", i):
            out += ".*"
            i += 2
        elif pattern[i] == "*":
            out += "[^/]*"
            i += 1
        elif pattern[i] == "?":
            out += "[^/]"
            i += 1
        else:
            out += re.escape(pattern[i])
            i += 1
    return re.compile("^" + out + "$")


inc = [ant_to_regex(p) for p in includes]
exc = [ant_to_regex(p) for p in excludes]
test_root = root / "source/dts-platform/src/test/java"
classes = [p for p in test_root.rglob("*.java") if re.search(r"(Test|IT|IntTest)\.java$", p.name)]


def compiled(rel):
    return any(r.match(rel) for r in inc) and not any(r.match(rel) for r in exc)


modeling = [p for p in classes if "modeling" in str(p.relative_to(test_root))]
missing_all = [p for p in classes if not compiled(str(p.relative_to(test_root)))]
missing_mod = [p for p in modeling if not compiled(str(p.relative_to(test_root)))]
print(f"testIncludes patterns: {len(includes)}, testExcludes: {len(excludes)}")
print(f"all platform test classes: {len(classes)}, not compiled: {len(missing_all)}")
print(f"modeling test classes: {len(modeling)}, not compiled: {len(missing_mod)}")
for p in sorted(missing_mod)[:8]:
    print("  e.g.", p.relative_to(test_root))
