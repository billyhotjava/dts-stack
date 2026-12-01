#!/usr/bin/env bash
set -euo pipefail

MANIFEST="${1:-worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json}"
python3 - "${MANIFEST}" <<'EOF'
import sys, json, hashlib, os

mpath = sys.argv[1]
data = json.load(open(mpath, encoding="utf-8"))
base = os.path.dirname(os.path.dirname(mpath))
checked = 0
mismatches = []

def walk(obj):
    global checked
    if isinstance(obj, dict):
        fp = obj.get("file") or obj.get("path") or obj.get("package")
        h = obj.get("sha256")
        if fp and h:
            p = os.path.join(base, fp)
            if os.path.exists(p):
                checked += 1
                actual = hashlib.sha256(open(p, "rb").read()).hexdigest()
                if actual != h:
                    mismatches.append((fp, h, actual))
        for v in obj.values():
            walk(v)
    elif isinstance(obj, list):
        for v in obj:
            walk(v)

walk(data)
print(f"[verify-delivery-manifest] checked={checked} mismatches={len(mismatches)}")
for fp, exp, act in mismatches:
    print(f"  MISMATCH {fp}: manifest={exp} actual={act}")
sys.exit(1 if mismatches else 0)
EOF
