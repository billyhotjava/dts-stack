#!/usr/bin/env python3
"""S10DC-194: real dbt reuse against disposable, network-isolated PostgreSQL."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[3]


def inside(output: Path) -> None:
    import psycopg2
    import yaml
    from psycopg2 import sql

    output.mkdir(parents=True, exist_ok=True)
    project = output / "project"
    (project / "models").mkdir(parents=True, exist_ok=True)
    (project / "macros").mkdir(exist_ok=True)
    shutil.copyfile(ROOT / "services/dts-dbt/macros/dts_platform/dts_schema_only.sql", project / "macros/dts_schema_only.sql")
    (project / "dbt_project.yml").write_text("name: ods_compat_qa\nversion: '1.0'\nconfig-version: 2\nprofile: qa\n")
    profiles = output / "profiles"
    profiles.mkdir(exist_ok=True)
    profile = profiles / "profiles.yml"
    profile.write_text(yaml.safe_dump({"qa": {"target": "qa", "outputs": {"qa": {
        "type": "postgres", "host": "127.0.0.1", "port": 5432, "user": "postgres",
        "password": "isolated_schema_qa", "dbname": "qa", "schema": "qa_ods", "threads": 2
    }}}}))
    profile.chmod(0o600)
    connection = psycopg2.connect(host="127.0.0.1", user="postgres", password="isolated_schema_qa", dbname="qa")
    connection.autocommit = True
    cases = [
        ("exact", "_dts_source_system", "varchar(200)", "varchar(200)", True, True, True),
        ("legacy_wider", "_dts_source_system", "varchar(200)", "varchar(500)", True, True, True),
        ("legacy_text", "_dts_source_system", "varchar(200)", "text", True, True, True),
        ("legacy_unbounded", "_dts_source_system", "varchar(200)", "varchar", True, True, True),
        ("technical_narrower", "_dts_source_system", "varchar(200)", "varchar(100)", True, True, False),
        ("technical_wrong_type", "_dts_source_system", "varchar(200)", "integer", True, True, False),
        ("business_wider", "project_name", "varchar(200)", "varchar(500)", True, True, False),
        ("reserved_unknown", "_dts_custom", "varchar(200)", "varchar(500)", True, True, False),
        ("non_landing", "_dts_source_system", "varchar(200)", "varchar(500)", False, True, False),
        ("nullability", "_dts_source_system", "varchar(200)", "varchar(200)", True, False, False),
        ("bounded_for_text", "_dts_source_system", "text", "varchar(500)", True, True, False),
    ]
    for name, size in [("_dts_source_table", 300), ("_dts_batch_id", 128), ("_dts_execution_id", 128),
                       ("_dts_task_id", 64), ("_dts_source_file", 500), ("_dts_source_sheet", 200), ("_dts_file_hash", 128)]:
        cases.append(("legacy" + name, name, "varchar(%d)" % size, "varchar(600)", True, True, True))
    # Model structure defaults and per-import metadata are distinct. Only known file
    # metadata literals and the production Shanghai import-time expression may be reused.
    default_cases = [
        ("default_business_literal", "project_name", "varchar(200)", None, "'legacy'::text", True, False),
        ("default_reserved_unknown", "_dts_custom", "varchar(128)", None, "'legacy'::text", True, False),
        ("default_row_number", "_dts_row_number", "integer", None, "1", True, False),
        ("default_runtime_function", "_dts_batch_id", "varchar(128)", None, "lower('BATCH'::text)", True, False),
        ("default_runtime_concat", "_dts_batch_id", "varchar(128)", None, "('batch'::text || '-1'::text)", True, False),
        ("default_non_landing", "_dts_batch_id", "varchar(128)", None, "'batch-1'::text", False, False),
        ("default_shanghai_time", "_dts_import_time", "timestamp", "CURRENT_TIMESTAMP", "timezone('Asia/Shanghai', now())", True, True),
        ("default_wrong_timezone", "_dts_import_time", "timestamp", "CURRENT_TIMESTAMP", "timezone('UTC', now())", True, False),
        ("default_business_timezone", "created_at", "timestamp", "CURRENT_TIMESTAMP", "timezone('Asia/Shanghai', now())", True, False),
        ("default_time_arithmetic", "_dts_import_time", "timestamp", "CURRENT_TIMESTAMP", "now() + interval '1 day'", True, False),
        ("default_non_landing_time", "_dts_import_time", "timestamp", "CURRENT_TIMESTAMP", "timezone('Asia/Shanghai', now())", False, False),
        ("default_declared_time", "created_at", "timestamp", "CURRENT_TIMESTAMP", "now()", True, True),
        ("default_declared_excel", "_dts_source_system", "varchar(200)", "EXCEL_SOURCE", "'excel'::text", True, True),
        ("default_declared_excel_wrong", "_dts_source_system", "varchar(200)", "EXCEL_SOURCE", "'other'::text", True, False),
        ("default_runtime_excel", "_dts_source_system", "varchar(200)", None, "'excel'::text", True, True),
        ("default_runtime_uncast", "_dts_batch_id", "varchar(128)", None, "'batch-1'", True, True),
        ("default_runtime_escaped", "_dts_batch_id", "varchar(128)", None, "'batch''one'::text", True, True),
        ("default_serial_key", "_dts_batch_id", "varchar(128)", None, "'batch-1'::text", True, True),
    ]
    for field, size in [("_dts_source_system", 200), ("_dts_source_table", 300), ("_dts_batch_id", 128),
                        ("_dts_execution_id", 128), ("_dts_task_id", 64), ("_dts_source_file", 500),
                        ("_dts_source_sheet", 200), ("_dts_file_hash", 128)]:
        default_cases.append(("default_literal" + field, field, "varchar(%d)" % size,
                              None, "'file-or-run'::character varying", True, True))
    defaults = {name: (declared, observed) for name, field, typ, declared, observed, landing, success in default_cases}
    cases.extend((name, field, typ, typ, landing, True, success)
                 for name, field, typ, declared, observed, landing, success in default_cases)
    before = {}
    with connection.cursor() as cursor:
        cursor.execute("create schema qa_ods")
        for name, field, expected, actual, landing, nullable, success in cases:
            declared_default, actual_default = defaults.get(name, (None, None))
            key = "bigserial" if name == "default_serial_key" else "bigint generated by default as identity"
            default_sql = " default " + actual_default if actual_default is not None else ""
            cursor.execute(sql.SQL("create table qa_ods.{} (id {} primary key, {} {} {}{})").format(
                sql.Identifier(name), sql.SQL(key), sql.Identifier(field), sql.SQL(actual),
                sql.SQL("" if nullable else "not null"), sql.SQL(default_sql)))
            value = ("2026-11-05 10:20:30" if actual == "timestamp" else
                     7 if actual == "integer" else "x" * (450 if actual in ("varchar(500)", "varchar(600)", "text", "varchar") else 50))
            cursor.execute(sql.SQL("insert into qa_ods.{} ({}) values (%s)").format(sql.Identifier(name), sql.Identifier(field)), (value,))
            columns = [{"name": "id", "data_type": "bigint", "nullable": False, "identity": True},
                       {"name": field, "data_type": expected, "nullable": True}]
            if declared_default is not None:
                columns[1]["default"] = declared_default
            config = {"materialized": "dts_schema_only", "dts_ods_landing": landing,
                      "dts_reuse_existing": True, "dts_columns": columns, "dts_primary_keys": ["id"]}
            text = "{{ config(" + ", ".join(k + "=" + repr(v) for k, v in config.items()) + ") }}\nselect 1\n"
            (project / "models" / (name + ".sql")).write_text(text)
            # Observe rows and complete physical definitions; reuse may not mutate either.
            cursor.execute(sql.SQL("select row_to_json(t)::text from qa_ods.{} t order by id").format(sql.Identifier(name)))
            rows = cursor.fetchall()
            cursor.execute("""select a.attrelid::bigint,a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull,a.attidentity,
                coalesce(pg_get_expr(d.adbin,d.adrelid),'') from pg_attribute a
                left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                where a.attrelid=%s::regclass and a.attnum>0 and not a.attisdropped order by a.attnum""", ("qa_ods." + name,))
            before[name] = (rows, cursor.fetchall())
    (project / "models/downstream.sql").write_text("{{ config(materialized='table') }} select * from {{ ref('legacy_wider') }}\n")
    log = output / "dbt.log"
    with log.open("w") as stream:
        completed = subprocess.run(["dbt", "run", "--project-dir", str(project), "--profiles-dir", str(profiles),
            "--no-partial-parse"], env={**os.environ, "DBT_SEND_ANONYMOUS_USAGE_STATS": "false", "DBT_USE_COLORS": "false"},
            stdout=stream, stderr=subprocess.STDOUT, timeout=180)
    report_path = project / "target/run_results.json"
    if not report_path.is_file():
        raise AssertionError("dbt did not execute model tests; see " + str(log))
    results = {v["unique_id"].split(".")[-1]: v for v in json.loads(report_path.read_text())["results"]}
    failures = []
    with connection.cursor() as cursor:
        for name, field, expected, actual, landing, nullable, success in cases:
            result = results.get(name, {})
            expected_status = "success" if success else "error"
            if result.get("status") != expected_status:
                failures.append(name + ": expected " + expected_status + ", got " + str(result.get("status")))
            expected_error = "MODEL_SCHEMA_DEFAULT_MISMATCH" if name in defaults else "MODEL_SCHEMA_STRUCTURE_MISMATCH"
            if not success and expected_error not in result.get("message", ""):
                failures.append(name + ": missing " + expected_error + " diagnostic")
            cursor.execute(sql.SQL("select row_to_json(t)::text from qa_ods.{} t order by id").format(sql.Identifier(name)))
            rows = cursor.fetchall()
            cursor.execute("""select a.attrelid::bigint,a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull,a.attidentity,
                coalesce(pg_get_expr(d.adbin,d.adrelid),'') from pg_attribute a
                left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                where a.attrelid=%s::regclass and a.attnum>0 and not a.attisdropped order by a.attnum""", ("qa_ods." + name,))
            if before[name] != (rows, cursor.fetchall()):
                failures.append(name + ": source OID, defaults, structure or rows were changed")
        if results.get("downstream", {}).get("status") != "success":
            failures.append("downstream: a reusable wider ODS column still blocks downstream models")
    connection.close()
    summary = {"caseCount": len(cases) + 1, "dbtExit": completed.returncode, "sourceRowsAndStructureUnchanged": True, "sourceOidAndDefaultsUnchanged": True,
               "scope": "disposable PostgreSQL, no live deployment access", "failures": failures,
               "results": {k: v.get("status") for k, v in results.items()}}
    (output / "result.json").write_text(json.dumps(summary, indent=2) + "\n")
    if failures:
        raise AssertionError("; ".join(failures))
    print("PASS %s real dbt ODS reuse cases; incompatible types/defaults blocked; source OIDs, rows and defaults unchanged" % (len(cases) + 1))


def isolated(output: Path) -> None:
    versions = {}
    for line in (ROOT / "imgversion.conf").read_text().splitlines():
        if line.startswith("IMAGE_DBT="): versions["dbt"] = line.split("=", 1)[1].strip()
    images = ["postgres:17.6", versions["dbt"]]
    for image in images:
        subprocess.run(["docker", "image", "inspect", image], check=True, stdout=subprocess.DEVNULL)
    output.mkdir(parents=True, exist_ok=True)
    cid = subprocess.check_output(["docker", "run", "--rm", "-d", "--network", "none",
        "--security-opt", "seccomp=unconfined", "--memory", "512m",
        "--tmpfs", "/var/lib/postgresql/data:rw,nosuid,size=384m",
        "-e", "POSTGRES_PASSWORD=isolated_schema_qa", "-e", "POSTGRES_DB=qa", images[0]], text=True).strip()
    assert re.fullmatch("[0-9a-f]{64}", cid)
    try:
        for attempt in range(40):
            ready = subprocess.run(["docker", "exec", cid, "pg_isready", "-U", "postgres", "-d", "qa"],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if ready.returncode == 0: break
            time.sleep(0.5)
        else: raise RuntimeError("Disposable PostgreSQL did not become ready")
        subprocess.run(["docker", "run", "--rm", "--network", "container:" + cid, "--security-opt", "seccomp=unconfined", "--memory", "1g",
            "-v", str(ROOT) + ":/repo:ro", "-v", str(output.resolve()) + ":/evidence",
            "--entrypoint", "python", images[1], "/repo/builds/dts-dbt/tests/schema-only-ods-compatibility-test.py",
            "--inside", "--output", "/evidence"], check=True)
    finally:
        subprocess.run(["docker", "rm", "-f", cid], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--run-isolated", action="store_true")
    mode.add_argument("--inside", action="store_true", help=argparse.SUPPRESS)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    if args.inside: inside(args.output)
    else: isolated(args.output)
