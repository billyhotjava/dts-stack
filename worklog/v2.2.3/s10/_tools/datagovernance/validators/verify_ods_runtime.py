#!/usr/bin/env python3
"""Exercise 17 ODS structures, ingestion and downstream dbt in disposable PostgreSQL schemas."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import argparse
import csv
import hashlib
import json
import os
import shutil
import subprocess
import tempfile
import uuid
from pathlib import Path
from urllib.parse import urlparse

import psycopg2
from psycopg2 import sql
import yaml
from business_assertions import verify_business


def run(root: Path, dbt: str, output: Path) -> None:
    output.unlink(missing_ok=True)
    dsn = os.environ["S10_ODS_QA_DSN"]
    connection = psycopg2.connect(dsn)
    connection.autocommit = True
    parsed = urlparse(dsn)
    results = {"scope": "isolated PostgreSQL; actual dbt macro and SQL; no deployed platform/browser acceptance", "domains": {}}
    schemas = []
    env = {**os.environ, "DBT_SEND_ANONYMOUS_USAGE_STATS": "false", "DBT_USE_COLORS": "false"}
    try:
        with connection.cursor() as cursor:
            cursor.execute("select version()")
            results["postgresVersion"] = cursor.fetchone()[0]
        with tempfile.TemporaryDirectory(prefix="s10-ods-runtime-") as temporary:
            temp = Path(temporary)
            for package, expected_models in [("pjm", 13), ("finance", 4)]:
                schema = "qa_s10_ods_" + package + "_" + uuid.uuid4().hex[:10]
                schemas.append(schema)
                profiles = temp / package / "profiles"
                profiles.mkdir(parents=True)
                profiles.joinpath("profiles.yml").write_text(yaml.safe_dump({"dts": {"target": "qa", "outputs": {"qa": {"type": "postgres", "host": parsed.hostname or "127.0.0.1", "port": parsed.port or 5432, "user": parsed.username, "password": parsed.password or "", "dbname": parsed.path.lstrip("/"), "schema": schema, "threads": 4}}}}))
                profiles.joinpath("profiles.yml").chmod(0o600)
                project = temp / package / "ods"
                shutil.copytree(root / package / "models/ods/dbt_model", project, ignore=shutil.ignore_patterns("target", "logs"))
                declarations = json.loads((project / "ods-tables.json").read_text())["tables"]
                assert len(declarations) == expected_models

                def execute(project_dir: Path, command: str, label: str, expect_success: bool = True) -> dict:
                    log = output.parent / f"{package}-{label}.log"
                    with log.open("w") as stream:
                        completed = subprocess.run([dbt, command, "--project-dir", str(project_dir), "--profiles-dir", str(profiles), "--no-partial-parse"], env=env, stdout=stream, stderr=subprocess.STDOUT)
                    report = project_dir / "target/run_results.json"
                    if expect_success:
                        assert completed.returncode == 0, f"{package} {label} failed; see {log}"
                        payload = json.loads(report.read_text())
                        assert all(r["status"] in ("success", "pass", "warn") for r in payload["results"]), label
                        return {"exitCode": 0, "statusCounts": {status: sum(r["status"] == status for r in payload["results"]) for status in ("success", "pass", "warn")}}
                    assert completed.returncode != 0, f"{label} should have been blocked"
                    assert "MODEL_SCHEMA_STRUCTURE_MISMATCH" in log.read_text(), label
                    return {"exitCode": completed.returncode, "expectedBlock": "MODEL_SCHEMA_STRUCTURE_MISMATCH"}

                created = execute(project, "build", "create")
                fixtures = {p.stem: p for p in (root / package / "testdata").rglob("ods_*.csv")}
                counts = {}
                before = {}
                for table in declarations:
                    name = table["name"]
                    with fixtures[name].open(encoding="utf-8-sig", newline="") as stream:
                        reader = csv.DictReader(stream)
                        values = [tuple(None if row[column] == "" else row[column] for column in table["businessColumns"]) for row in reader]
                    with connection.cursor() as cursor:
                        insert = sql.SQL("insert into {}.{} ({}) values ({})").format(sql.Identifier(schema), sql.Identifier(name), sql.SQL(",").join(map(sql.Identifier, table["businessColumns"])), sql.SQL(",").join(sql.Placeholder() for _ in table["businessColumns"]))
                        cursor.executemany(insert, values)
                        cursor.execute(sql.SQL("select count(*),count(distinct id),count(_dts_import_time),min(_dts_source_system) from {}.{}").format(sql.Identifier(schema), sql.Identifier(name)))
                        actual, ids, imported, source = cursor.fetchone()
                        assert actual == ids == imported == table["fixtureRows"] and source == "excel", name
                        counts[name] = actual
                        cursor.execute(sql.SQL("select md5(string_agg(row_to_json(t)::text,',' order by id)) from {}.{} t").format(sql.Identifier(schema), sql.Identifier(name)))
                        before[name] = cursor.fetchone()[0]
                reused = execute(project, "build", "reuse")
                with connection.cursor() as cursor:
                    for name, fingerprint in before.items():
                        cursor.execute(sql.SQL("select md5(string_agg(row_to_json(t)::text,',' order by id)) from {}.{} t").format(sql.Identifier(schema), sql.Identifier(name)))
                        assert cursor.fetchone()[0] == fingerprint, "rebuild changed ODS rows: " + name

                downstream = temp / package / "downstream"
                shutil.copytree(root / package / "models/dbt_model", downstream, ignore=shutil.ignore_patterns("target", "logs"))
                for source_file in (downstream / "models").glob("*sources*.yml"):
                    payload = yaml.safe_load(source_file.read_text())
                    for source in payload.get("sources", []): source["schema"] = schema
                    source_file.write_text(yaml.safe_dump(payload, allow_unicode=True, sort_keys=False))
                downstream_result = execute(downstream, "build", "downstream")
                business_result = verify_business(connection, root / package / "testdata", package, schema)

                # An existing incompatible table is a hard failure and must retain its data.
                bad_name = declarations[0]["name"]
                with connection.cursor() as cursor:
                    cursor.execute(sql.SQL("alter table {}.{} add column qa_incompatible text default 'preserve-me'").format(sql.Identifier(schema), sql.Identifier(bad_name)))
                blocked = execute(project, "run", "incompatible", expect_success=False)
                with connection.cursor() as cursor:
                    cursor.execute(sql.SQL("select count(*) from {}.{} where qa_incompatible='preserve-me'").format(sql.Identifier(schema), sql.Identifier(bad_name)))
                    assert cursor.fetchone()[0] == counts[bad_name]
                results["domains"][package] = {"schema": schema, "odsModels": expected_models, "fixtureRows": counts, "create": created, "reuse": reused, "dataPreserved": True, "downstream": downstream_result, "businessResults": business_result, "incompatibleTable": blocked}
            results["totalOdsModels"] = sum(d["odsModels"] for d in results["domains"].values())
            results["totalFixtureRows"] = sum(sum(d["fixtureRows"].values()) for d in results["domains"].values())
            assert results["totalOdsModels"] == 17 and results["totalFixtureRows"] == 364
            results["status"] = "PASS"
            output.write_text(json.dumps(results, ensure_ascii=False, indent=2) + "\n")
    finally:
        with connection.cursor() as cursor:
            for schema in schemas:
                cursor.execute(sql.SQL("drop schema if exists {} cascade").format(sql.Identifier(schema)))
        connection.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dbt", default="dbt")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    run(ASSETS, args.dbt, args.output)
