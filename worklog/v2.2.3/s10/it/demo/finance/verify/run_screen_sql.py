"""Run every SQL data source of the given screens against a PostgreSQL container and record the results.

Variables take the screen's default values: an optional [[ ... ]] block is kept only when every variable in it has
a value, and {{name}} becomes a quoted literal, as the platform's native-query parameters do. The results double as
the preview fixtures: they are keyed by the raw query text the browser sends.

python3 run_screen_sql.py <container> <database> <out.json> <screen.json...>
"""
from __future__ import annotations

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


def execute(container: str, database: str, sql: str) -> tuple[list[str], list[list], str | None]:
    wrapped = f"SELECT row_to_json(t)::text FROM ({sql.strip().rstrip(';')}) t"
    done = subprocess.run(["docker", "exec", "-i", container, "psql", "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1",
                           "-U", "postgres", "-d", database], input=wrapped, capture_output=True, text=True)
    if done.returncode != 0:
        return [], [], done.stderr.strip().splitlines()[-1] if done.stderr.strip() else "psql failed"
    rows = [json.loads(line, object_pairs_hook=OrderedDict) for line in done.stdout.splitlines() if line]
    cols = list(rows[0].keys()) if rows else []
    return cols, [list(r.values()) for r in rows], None


def main() -> int:
    container, database, out, *screens = sys.argv[1:]
    results, failed = {}, 0
    for path in screens:
        screen = json.load(open(path, encoding="utf-8"))
        screen = screen.get("config", screen)
        values = {v["key"]: str(v.get("defaultValue") or "") for v in screen.get("globalVariables", [])}
        for comp in screen["components"]:
            query = ((comp.get("dataSource") or {}).get("sqlConfig") or {}).get("query")
            if not query:
                continue
            cols, rows, error = execute(container, database, render(query, values))
            failed += error is not None
            results[query] = {"screen": path.rsplit("/", 1)[-1], "component": comp["id"], "cols": cols, "rows": rows, "error": error}
            print(f"{'ERR' if error else 'ok '} {comp['id']:<22} rows={len(rows):<3} cols={cols[:6]} {error or ''}")
    json.dump(results, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1, default=str)
    print(f"{len(results)} queries, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
