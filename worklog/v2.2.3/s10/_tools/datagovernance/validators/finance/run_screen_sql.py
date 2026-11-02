"""Run every SQL data source of the finance screens against a PostgreSQL container.

Each query runs with all filters empty (全部), then once per filter set to the first value its own option query
returns, then with every filter set. Variables follow the platform's native-query rules: an optional [[ ... ]]
block is kept only when every variable in it has a value, and {{name}} becomes a quoted literal. The empty-filter
results are written as preview fixtures keyed by the raw query text.

python3 run_screen_sql.py <container> <database> <out.json> <screen.json...>
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import json
import re
import subprocess
import sys
from collections import OrderedDict

OPTIONAL = re.compile(r"\[\[(.*?)\]\]", re.S)
VARIABLE = re.compile(r"\{\{(\w+)\}\}")


def render(query: str, values: dict[str, str]) -> str:
    def block(match: re.Match) -> str:
        names = VARIABLE.findall(match.group(1))
        return match.group(1) if all(values.get(n) for n in names) else ""
    text = OPTIONAL.sub(block, query)
    return VARIABLE.sub(lambda m: "'" + values.get(m.group(1), "").replace("'", "''") + "'", text)


def execute(container: str, database: str, sql: str):
    wrapped = f"SELECT row_to_json(t)::text FROM ({sql.strip().rstrip(';')}) t"
    done = subprocess.run(["docker", "exec", "-i", container, "psql", "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1",
                           "-h", "127.0.0.1", "-U", "postgres", "-d", database], input=wrapped, capture_output=True, text=True)
    if done.returncode != 0:
        return [], [], (done.stderr.strip().splitlines() or ["psql failed"])[-1]
    rows = [json.loads(line, object_pairs_hook=OrderedDict) for line in done.stdout.splitlines() if line]
    return (list(rows[0].keys()) if rows else []), [list(r.values()) for r in rows], None


def main() -> int:
    container, database, out, *screens = sys.argv[1:]
    results, failed, runs = {}, 0, 0
    for path in screens:
        screen = json.load(open(path, encoding="utf-8"))
        keys = [v["key"] for v in screen["globalVariables"]]
        empty = {k: "" for k in keys}
        samples = {}
        for comp in screen["components"]:
            sql = (comp.get("dataSource") or {}).get("sqlConfig") or {}
            key = comp.get("config", {}).get("variableKey")
            if comp["type"] == "filter-select" and key:
                _, rows, error = execute(container, database, render(sql["query"], empty))
                samples[key] = str(rows[0][1]) if rows and not error else ""
        cases = [("全部", empty)] + [(f"{k}={samples[k]}", {**empty, k: samples[k]}) for k in keys if samples.get(k)]
        # Dependent filters: the first employee/project option need not belong to the first department.
        cases.append(("全部筛选", {**empty, **{k: v for k, v in samples.items() if k in keys}}))
        name = path.rsplit("/", 1)[-1]
        for comp in screen["components"]:
            query = ((comp.get("dataSource") or {}).get("sqlConfig") or {}).get("query")
            if not query:
                continue
            summary = []
            for label, values in cases:
                cols, rows, error = execute(container, database, render(query, values))
                runs += 1
                failed += error is not None
                summary.append(f"{label}:{'ERR ' + error if error else len(rows)}")
                if label == "全部":
                    results[query] = {"screen": name, "component": comp["id"], "cols": cols, "rows": rows, "error": error}
            print(f"{name[:26]:<26} {comp['id']:<24} " + "  ".join(summary))
    json.dump(results, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1, default=str)
    print(f"{len(results)} queries, {runs} executions, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
