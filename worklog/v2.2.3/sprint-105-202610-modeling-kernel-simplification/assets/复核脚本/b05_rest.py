"""B05: modeling REST surface, same file filter as the Sprint-105 baseline command."""
import re
import subprocess
import sys

rev = sys.argv[1]
base = "source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/"
names = subprocess.run(["git", "ls-tree", "--name-only", f"{rev}:{base}"], capture_output=True, text=True, check=True).stdout.split()
picked = [n for n in names if re.search(r"model|dimension|warehouse|standard|glossary|wordroot", n, re.I)]
files = [n for n in picked if n.endswith(".java")]
lines = method = request = 0
for n in files:
    src = subprocess.run(["git", "show", f"{rev}:{base}{n}"], capture_output=True, text=True, check=True).stdout
    lines += src.count("\n")
    method += len(re.findall(r"@(Get|Post|Put|Delete|Patch)Mapping", src))
    request += len(re.findall(r"@RequestMapping", src))
resources = [n for n in files if n.endswith("Resource.java")]
print(f"{rev}: entries={len(picked)} java={len(files)} *Resource={len(resources)} lines={lines} "
      f"method-level mappings={method} @RequestMapping={request} total-annotations={method + request}")
