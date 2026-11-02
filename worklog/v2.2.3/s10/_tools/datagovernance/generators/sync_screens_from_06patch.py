#!/usr/bin/env python3
"""Copy the S10 screens from 06patch, their single source since 2026-10-26, into this it/ byte for byte.

The site imported the 06patch screens and keeps them through the upgrade, so the 18 screens (PJM 12, equipment 2,
finance 4) are edited only in worklog/06patch/it/ and copied here unchanged. v2.2.3's import normalizer accepts them
(they stay schema v1) and both branches' equipment gantt read the same columns.

  python3 sync_screens_from_06patch.py --commit <06patch commit>   copy, record screens-from-06patch.json and update
                                                                   CONTENT-SHA256SUMS, content-index.json and
                                                                   delivery-manifest.json
  python3 sync_screens_from_06patch.py --check                     every copy still matches the recorded bytes
  python3 sync_screens_from_06patch.py --reseal [PATH ...]         refresh the CONTENT-SHA256SUMS lines of the copies,
                                                                   the record, the indexes and the given paths only

Run from any directory with git and Python 3.7+. After --commit run manage.py sync (reseals manifest.json) and
check_screens.cjs > screens-verification.json, then --reseal, check_content.py and manage.py check.
"""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import os
import argparse
import hashlib
import json
import subprocess
import sys
from pathlib import Path

IT = ASSETS
SOURCE_ROOT = "worklog/06patch/it"
RECORD = "06-delivery/provenance/screens-from-06patch.json"
PJM = ["budget-board", "drill-budget", "drill-execution", "drill-quality", "drill-risk", "drill-tech-state",
       "execution-board", "overview", "quality-board", "risk-board", "strategic-overview", "tech-state-board"]
FINANCE = ["budget-execution", "contract-balance", "personal-balance", "research-fund"]
# 06patch path -> paths here. The tracking screen also replaces the PJM-era copy that tests keep equal to it.
MAPPING = [('eqp/screens/eqp-tracking-06patch-20261026-r3.json', ['05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json']), ('eqp/screens/eqp-risk-06patch-20261026.json', ['05-applications/eqp/current/gpmc-eqp-risk-20261026.json']), ('finance/screens/s10-fin-budget-execution.json', ['05-applications/finance/current/s10-fin-budget-execution.json']), ('finance/screens/s10-fin-contract-balance.json', ['05-applications/finance/current/s10-fin-contract-balance.json']), ('finance/screens/s10-fin-personal-balance.json', ['05-applications/finance/current/s10-fin-personal-balance.json']), ('finance/screens/s10-fin-research-fund.json', ['05-applications/finance/current/s10-fin-research-fund.json']), ('pjm/screens/gpmc-budget-board-v4.json', ['05-applications/pjm/current/gpmc-budget-board-v4.json']), ('pjm/screens/gpmc-drill-budget-v4.json', ['05-applications/pjm/current/gpmc-drill-budget-v4.json']), ('pjm/screens/gpmc-drill-execution-v4.json', ['05-applications/pjm/current/gpmc-drill-execution-v4.json']), ('pjm/screens/gpmc-drill-quality-v4.json', ['05-applications/pjm/current/gpmc-drill-quality-v4.json']), ('pjm/screens/gpmc-drill-risk-v4.json', ['05-applications/pjm/current/gpmc-drill-risk-v4.json']), ('pjm/screens/gpmc-drill-tech-state-v4.json', ['05-applications/pjm/current/gpmc-drill-tech-state-v4.json']), ('pjm/screens/gpmc-execution-board-v4.json', ['05-applications/pjm/current/gpmc-execution-board-v4.json']), ('pjm/screens/gpmc-overview-v4.json', ['05-applications/pjm/current/gpmc-overview-v4.json']), ('pjm/screens/gpmc-quality-board-v4.json', ['05-applications/pjm/current/gpmc-quality-board-v4.json']), ('pjm/screens/gpmc-risk-board-v4.json', ['05-applications/pjm/current/gpmc-risk-board-v4.json']), ('pjm/screens/gpmc-strategic-overview-v4.json', ['05-applications/pjm/current/gpmc-strategic-overview-v4.json']), ('pjm/screens/gpmc-tech-state-board-v4.json', ['05-applications/pjm/current/gpmc-tech-state-board-v4.json'])]



def sha(data):
    return hashlib.sha256(data).hexdigest()


def git(*args):
    return subprocess.run(["git", "-C", str(IT)] + list(args), check=True, stdout=subprocess.PIPE).stdout


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def sync(ref):
    commit = git("rev-parse", "--verify", ref + "^{commit}").decode().strip()
    files = {}
    for source, targets in MAPPING:
        data = git("show", "%s:%s/%s" % (commit, SOURCE_ROOT, source))
        version = json.loads(data.decode("utf-8"))["schemaVersion"]
        for target in targets:
            (IT / target).write_bytes(data)
            files[target] = {"source": "%s/%s" % (SOURCE_ROOT, source), "sha256": sha(data), "schemaVersion": version}
    write_json(IT / RECORD, {"source": {"branch": "06patch", "commit": commit, "root": SOURCE_ROOT},
                             "rule": "edit the screens in 06patch only; this directory holds byte-for-byte copies",
                             "files": files})

    index_path = IT / '06-delivery/content-index.json'
    index = json.loads(index_path.read_text())
    known = {f["path"]: f for f in index["files"]}
    for path, entry in files.items():
        if path in known:
            item = known[path]
            item["sha256"] = entry["sha256"]
            item["origin"] = {"branch": "06patch", "commit": commit, "path": entry["source"], "sha256": entry["sha256"]}
            item["transform"] = "copied byte for byte from 06patch (single source since 2026-10-26)"
    for path in (RECORD, os.path.relpath(__file__, IT)):
        digest = sha((IT / path).read_bytes())
        if path not in known:
            index["files"].append({"path": path, "kind": "support", "sha256": digest})
        else:
            known[path]["sha256"] = digest
    write_json(index_path, index)

    delivery_path = IT / '06-delivery/delivery-manifest.json'
    delivery = json.loads(delivery_path.read_text())

    def refresh(node):
        if isinstance(node, dict):
            for key in ("file", "canonicalCompatibilityFile"):
                if node.get(key) in files and "sha256" in node:
                    node["sha256"] = files[node[key]]["sha256"]
            for value in node.values():
                refresh(value)
        elif isinstance(node, list):
            for value in node:
                refresh(value)

    refresh(delivery)
    write_json(delivery_path, delivery)
    reseal()
    print(json.dumps({"commit": commit, "copied": len(files)}, indent=2))


def reseal(extra=()):
    """Refresh only the checksum lines this sync owns, so unrelated drift still fails sha256sum -c."""
    record = json.loads((IT / RECORD).read_text())
    owned = list(record["files"]) + [RECORD, os.path.relpath(__file__, IT), "06-delivery/content-index.json", "06-delivery/delivery-manifest.json",
                                     "../_tools/datagovernance/legacy-inputs/catalog/manifest.json", "06-delivery/acceptance/screens-verification.json"] + list(extra)
    sums = IT / '06-delivery/CONTENT-SHA256SUMS'
    listed = dict(reversed(line.split("  ", 1)) for line in sums.read_text().splitlines())
    for path in owned:
        if path in listed or path in (RECORD, os.path.relpath(__file__, IT)) or path in extra:
            listed[path] = sha((IT / path).read_bytes())
    sums.write_text("".join("%s  %s\n" % (listed[p], p) for p in sorted(listed)))


def check():
    record = json.loads((IT / RECORD).read_text())
    bad = [path for path, entry in record["files"].items() if sha((IT / path).read_bytes()) != entry["sha256"]]
    if bad:
        sys.exit("screens changed here instead of in 06patch: " + ", ".join(bad))
    print(json.dumps({"status": "PASS", "commit": record["source"]["commit"], "files": len(record["files"])}, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--commit", help="06patch commit or ref to copy from")
    group.add_argument("--check", action="store_true")
    group.add_argument("--reseal", nargs="*", metavar="PATH")
    args = parser.parse_args()
    if args.check:
        check()
    elif args.reseal is not None:
        reseal(args.reseal)
    else:
        sync(args.commit)
