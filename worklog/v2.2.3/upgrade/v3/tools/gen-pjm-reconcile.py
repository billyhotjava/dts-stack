"""Generate the PJM reconciliation inputs of lib/pjm-legacy.sh from a built PJM model ZIP.

Development side only (the site needs Bash and the PG container). Reads target/manifest.json and
target/catalog.json of the ZIP and writes, next to the other v3 SQL:

- sql/pjm-model-reconcile.sql: one block per non-ODS model, in dependency order: its compiled SQL with
  every upstream model renamed to the CTE "__pjm_<model>" and every ODS read from public, plus the
  upstream models it needs (dependencies first). lib/pjm-legacy.sh chains these blocks into a query that
  recomputes the model from the ODS tables alone. current_date is replaced by :'asof_<dwd model>' so a
  recomputation can use the date the compared table was built on.
- sql/pjm-ods-expected.tsv: the column declaration of each ODS model (as dts_schema_only checks it).

Usage: python3 -I tools/gen-pjm-reconcile.py PJM_MODEL.zip
"""
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path

PACKAGE = "pm_analytics_v3"
EXCLUDED = {"etl_time"}
# Lineage of the ODS row a value came from; it changes on every re-import (sprint107 F2 D28/D31).
TECHNICAL = {"source_row_id", "source_imported_at", "imported_at", "source_system", "source_table"}
ROW_ID_KEY = re.compile(r"concat\(\s*'[a-z_]+:'\s*,\s*[a-z_]+\.source_row_id\s*\)\s+AS\s+([a-z_][a-z0-9_]*)", re.I)
CURRENT_DATE = re.compile(r"\bcurrent_date\b", re.I)
NAME = re.compile(r"^[a-z_][a-z0-9_]*$")


def layer(name):
    for prefix, value in (("ods_", "ods"), ("stg_", "stg"), ("dim_", "dim"), ("biz_dwd_", "dwd"),
                          ("biz_dws_", "dws"), ("biz_ads_", "ads")):
        if name.startswith(prefix):
            return value
    raise SystemExit(f"unknown layer: {name}")


def main(zip_path):
    raw = Path(zip_path).read_bytes()
    with zipfile.ZipFile(zip_path) as archive:
        manifest = json.loads(archive.read("target/manifest.json"))
        catalog = json.loads(archive.read("target/catalog.json"))
    models = {key: node for key, node in manifest["nodes"].items()
              if node["resource_type"] == "model" and node["package_name"] == PACKAGE}
    names = {key: node["name"] for key, node in models.items()}
    for name in names.values():
        if not NAME.match(name):
            raise SystemExit(f"unsafe model name: {name}")
    ods = {key for key, node in models.items() if node["config"]["materialized"] == "dts_schema_only"}
    if {layer(names[key]) for key in ods} != {"ods"} or len(ods) != 10:
        raise SystemExit("expected exactly 10 ODS models declared with dts_schema_only")
    timed = {key for key, node in models.items() if CURRENT_DATE.search(node["compiled_code"])}
    if {layer(names[key]) for key in timed} - {"dwd"}:
        raise SystemExit("current_date outside dwd models; the asof parameters assume dwd only")

    def rewrite(key):
        code = models[key]["compiled_code"].strip()
        for other in models:
            replacement = f'public."{names[other]}"' if other in ods else f'"__pjm_{names[other]}"'
            code = code.replace(models[other]["relation_name"], replacement)
        if '"biadmin".' in code or code.endswith(";"):
            raise SystemExit(f"unrewritten relation or trailing semicolon in {names[key]}")
        if key in timed:
            code = CURRENT_DATE.sub(f"(:'asof_{names[key]}')::date", code)
        return code

    def upstream(key, seen):
        for dep in models[key]["depends_on"]["nodes"]:
            if dep not in models:
                raise SystemExit(f"{names[key]} depends on {dep} outside the package")
            if dep not in ods and dep not in seen:
                upstream(dep, seen)
                seen[dep] = None
        return seen

    order = {}
    for key in sorted(models, key=lambda k: names[k]):
        if key not in ods:
            upstream(key, order)
            order[key] = None

    lines = [
        f"-- generated-from: {Path(zip_path).name} sha256={hashlib.sha256(raw).hexdigest()} "
        f"models={len(order)} ods={len(ods)}",
        "-- generator: tools/gen-pjm-reconcile.py; regenerate instead of editing",
    ]
    for key in order:
        name = names[key]
        chain = list(upstream(key, {}))
        asof = sorted(names[k] for k in chain + [key] if k in timed)
        code = models[key]["compiled_code"]
        technical = TECHNICAL | {match.lower() for match in ROW_ID_KEY.findall(code)}
        columns = sorted(catalog["nodes"][key]["columns"].values(), key=lambda column: column["index"])
        classes = ",".join(
            f"{c['name']}:{'x' if c['name'] in EXCLUDED else 't' if c['name'] in technical else 'b'}"
            for c in columns)
        lines += [f"-- @@model {name} {layer(name)} {'t' if key in timed else 'f'} {','.join(asof) or '-'} "
                  f"{','.join(names[dep] for dep in chain) or '-'}",
                  f"-- @@columns {classes}",
                  rewrite(key),
                  "-- @@end"]
    out = Path(__file__).resolve().parent.parent / "sql"
    (out / "pjm-model-reconcile.sql").write_text("\n".join(lines) + "\n", encoding="utf-8")

    expected = [lines[0].replace("-- ", "# ", 1), "# table\tordinal\tcolumn\ttype\tnullable\tclass\tidentity\tdefault"]
    for key in sorted(ods, key=lambda k: names[k]):
        config = models[key]["config"]
        keys = set(config.get("dts_primary_keys") or [])
        for index, column in enumerate(config["dts_columns"], 1):
            kind = "k" if column["name"] in keys else "d" if column["name"].startswith("_dts_") else "b"
            expected.append(f"{names[key]}\t{index}\t{column['name']}\t{column['data_type']}\t"
                            f"{'t' if column['nullable'] else 'f'}\t{kind}\t{'t' if column.get('identity') else 'f'}\t"
                            f"{column.get('default') or '-'}")
    (out / "pjm-ods-expected.tsv").write_text("\n".join(expected) + "\n", encoding="utf-8")
    print(f"PASS generated {len(order)} model blocks ({len(timed)} date-dependent) and {len(ods)} ODS declarations")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    main(sys.argv[1])
