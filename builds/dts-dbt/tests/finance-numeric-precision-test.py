#!/usr/bin/env python3
"""S10DC-211/212: exact finance amounts through real dbt and isolated PostgreSQL."""
from __future__ import annotations
import argparse
from collections import defaultdict
from decimal import Decimal, ROUND_HALF_UP, getcontext
import importlib.util
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
BUILDER = ROOT / "worklog/v2.2.3/s10/_tools/datagovernance/generators/build_other_domain_packages.py"
SCHEMA = "qa_finance_precision"
getcontext().prec = 80

RESEARCH = [
    ("precise", "EXACT", "12345.67890123456789", "12000.00000000000003", "345.67890123456786", "2345.00000000000001"),
    ("negative", "EXACT", "-12.34567890123456789", "0", "0.00000000000000001", "1.11111111111111111"),
    ("positive_exp", "EXPONENT", "1.23E+05", "1.234E+4", "1E-7", "2E3"),
    ("large", "EXACT", "9007199254740993.123456789", "0.000000001", "0", "0.000000001"),
    ("grouped", "EXACT", "1,234,567.123456789", "0", "0", "123.000000001"),
    ("small_1", "SMALL", "0.0000001", "0", "0", "0"),
    ("small_2", "SMALL", "0.0000002", "0", "0", "0"),
]
BUDGET = [
    ("detail", "PROJECT_1", "1800.123456", "1710.654321"),
    ("small", "PROJECT_1", "0.000001", "0.000002"),
    ("large", "PROJECT_LARGE", "9999999999999999.123456", "1234567890123456.654321"),
    ("negative", "PROJECT_NEGATIVE", "-1.234567", "-2.345678"),
    ("round_six", "PROJECT_ROUND", "1.1234567", "0"),
]
MACRO_CASES = [
    ("decimal", "1234.56789123456789", "1234.56789123456789"),
    ("positive_exponent", "1.23E+05", "123000"),
    ("integer_exponent", "2E6", "2000000"),
    ("negative_exponent", "1.234567890123456789E-3", "0.001234567890123456789"),
    ("signed_exponent", "-1.234567890123456789E-3", "-0.001234567890123456789"),
    ("grouped", "1,234,567.123456789", "1234567.123456789"),
    ("fullwidth", "１２３．４５６７８９", "123.456789"),
    ("existing_unit", "28天", "28"),
    ("existing_percent", "72.4%", "72.4"),
    ("placeholder", "N/A", None),
]
MODELS = [
    "stg_fin__research_fund", "biz_dwd_research_fund", "biz_dws_research_fund_by_channel",
    "dim_research_project_phase", "biz_ads_research_fund_status",
    "stg_fin__budget", "biz_dwd_budget", "biz_dws_budget_by_project", "biz_dws_budget_by_dept",
    "biz_ads_budget_project_progress", "precision_macro_probe",
]


def amount(raw: str) -> Decimal:
    return Decimal(raw.replace(",", ""))


def inside(output: Path) -> None:
    import psycopg2
    import yaml
    from psycopg2 import sql

    output.mkdir(parents=True, exist_ok=True)
    project = output / "project"
    project.mkdir()
    sys.dont_write_bytecode = True
    spec = importlib.util.spec_from_file_location("finance_precision_builder", BUILDER)
    builder = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(builder)
    builder.extract("finance", project)
    platform_copies = builder.platform_macros.check(project)
    profiles = output / "profiles"
    profiles.mkdir()
    profile = profiles / "profiles.yml"
    profile.write_text(yaml.safe_dump({"dts": {"target": "qa", "outputs": {"qa": {
        "type": "postgres", "host": "127.0.0.1", "port": 5432, "user": "postgres",
        "password": "isolated_finance_qa", "dbname": "qa", "schema": SCHEMA, "threads": 2
    }}}}))
    profile.chmod(0o600)
    literal = lambda text: "'" + text.replace("'", "''") + "'"
    values = ",\n".join("(" + literal(label) + ", " + literal(raw) + ")" for label, raw, _ in MACRO_CASES)
    (project / "models/precision_macro_probe.sql").write_text(
        "{{ config(materialized='view') }}\n"
        "with inputs(label, raw_value) as (values\n" + values + ")\n"
        "select label, {{ fin_parse_numeric_safe('raw_value') }} as actual from inputs\n")

    connection = psycopg2.connect(host="127.0.0.1", user="postgres", password="isolated_finance_qa", dbname="qa")
    connection.autocommit = True
    with connection.cursor() as cursor:
        cursor.execute(sql.SQL("create schema {}").format(sql.Identifier(SCHEMA)))
        research_columns = ["project_model", "channel", "dept_name", "client_unit", "cycle", "cycle_start",
                            "cycle_end", "total_fund", "received_fund", "arrears_fund", "total_spent", "is_major_project"]
        budget_columns = ["project_no", "budget_no", "dept_name", "budget_content", "cycle", "cycle_start",
                          "cycle_end", "total_budget", "book_cost", "is_major_project"]
        for table, columns in [("ods_finance_research_fund", research_columns), ("ods_finance_budget", budget_columns)]:
            cursor.execute(sql.SQL("create table {}.{} (id bigint primary key, _dts_import_time timestamp, {})").format(
                sql.Identifier(SCHEMA), sql.Identifier(table),
                sql.SQL(", ").join(sql.SQL("{} varchar(500)").format(sql.Identifier(name)) for name in columns)))
        for index, (name, channel, total, received, arrears, spent) in enumerate(RESEARCH, 1):
            row = [index, name, channel, "DEPT", "CLIENT", "2026.01-2027.12", None, None,
                   total, received, arrears, spent, "是"]
            cursor.execute(sql.SQL("insert into {}.ods_finance_research_fund (id, {}) values ({})").format(
                sql.Identifier(SCHEMA), sql.SQL(", ").join(map(sql.Identifier, research_columns)),
                sql.SQL(", ").join([sql.Placeholder()] * len(row))), row)
        for index, (name, project_no, total, cost) in enumerate(BUDGET, 1):
            row = [index, project_no, name, "DEPT", "采购-" + name, "2026.01-2027.12", None, None, total, cost, "是"]
            cursor.execute(sql.SQL("insert into {}.ods_finance_budget (id, {}) values ({})").format(
                sql.Identifier(SCHEMA), sql.SQL(", ").join(map(sql.Identifier, budget_columns)),
                sql.SQL(", ").join([sql.Placeholder()] * len(row))), row)

    log = output / "dbt.log"
    with log.open("w") as stream:
        completed = subprocess.run(["dbt", "run", "--project-dir", str(project), "--profiles-dir", str(profiles),
            "--no-partial-parse", "--select", *MODELS],
            env={**os.environ, "DBT_SEND_ANONYMOUS_USAGE_STATS": "false", "DBT_USE_COLORS": "false"},
            stdout=stream, stderr=subprocess.STDOUT, timeout=240)
    result_path = project / "target/run_results.json"
    if not result_path.is_file():
        raise AssertionError("dbt did not execute finance models; see " + str(log))
    results = {entry["unique_id"].split(".")[-1]: entry for entry in json.loads(result_path.read_text())["results"]}
    failures = []
    checks = 0

    def check(label, actual, expected):
        nonlocal checks
        checks += 1
        if actual != expected:
            failures.append({"check": label, "expected": str(expected), "actual": str(actual)})

    check("dbt_exit", completed.returncode, 0)
    for model in MODELS:
        check("dbt:" + model, results.get(model, {}).get("status"), "success")
    research_expected = {}
    research_groups = defaultdict(lambda: [Decimal(0)] * 4)
    for name, channel, total, received, arrears, spent in RESEARCH:
        values = [amount(total), amount(received), amount(arrears), amount(spent)]
        research_expected[name] = values + [values[0] - values[3], max(values[0] - values[1], Decimal(0))]
        research_groups[channel] = [a + b for a, b in zip(research_groups[channel], values)]
    budget_expected = {}
    budget_groups = defaultdict(lambda: [Decimal(0)] * 4)
    for name, project_no, total, cost in BUDGET:
        total_amount, cost_amount = (amount(value).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP) for value in (total, cost))
        values = [total_amount, cost_amount, total_amount - cost_amount, max(cost_amount - total_amount, Decimal(0))]
        budget_expected[name] = values
        budget_groups[project_no] = [a + b for a, b in zip(budget_groups[project_no], values)]

    with connection.cursor() as cursor:
        def rows(model, key, columns, expected):
            cursor.execute("select to_regclass(%s)", (SCHEMA + "." + model,))
            if cursor.fetchone()[0] is None:
                check(model + ":relation_exists", False, True)
                return
            cursor.execute(sql.SQL("select {}, {} from {}.{}").format(sql.Identifier(key),
                sql.SQL(", ").join(map(sql.Identifier, columns)), sql.Identifier(SCHEMA), sql.Identifier(model)))
            actual = {row[0]: list(row[1:]) for row in cursor.fetchall()}
            check(model + ":row_keys", sorted(actual), sorted(expected))
            for name, wanted in expected.items():
                if name in actual:
                    check(model + ":" + name, actual[name], wanted)

        fund_fields = ["total_fund", "received_fund", "arrears_fund", "total_spent"]
        rows("stg_fin__research_fund", "project_model", fund_fields,
             {name: values[:4] for name, values in research_expected.items()})
        for model in ("biz_dwd_research_fund", "biz_ads_research_fund_status"):
            rows(model, "project_model", fund_fields + ["remaining_fund", "pending_receipt"], research_expected)
        rows("biz_dws_research_fund_by_channel", "channel", fund_fields, dict(research_groups))
        budget_fields = ["total_budget", "book_cost", "remaining_budget", "overrun_amount"]
        rows("stg_fin__budget", "budget_no", budget_fields[:2],
             {name: values[:2] for name, values in budget_expected.items()})
        rows("biz_dwd_budget", "budget_no", budget_fields, budget_expected)
        rows("biz_dws_budget_by_project", "project_no", budget_fields, dict(budget_groups))
        rows("biz_dws_budget_by_dept", "dept_name", budget_fields[:3],
             {"DEPT": [sum(values[i] for values in budget_groups.values()) for i in range(3)]})
        rows("biz_ads_budget_project_progress", "project_no", budget_fields[:3],
             {name: values[:3] for name, values in budget_groups.items()})
        rows("precision_macro_probe", "label", ["actual"],
             {name: [Decimal(expected) if expected is not None else None] for name, _, expected in MACRO_CASES})
        if results.get("stg_fin__budget", {}).get("status") == "success":
            cursor.execute(sql.SQL("select budget_no, scale(total_budget), scale(book_cost) from {}.stg_fin__budget").format(
                sql.Identifier(SCHEMA)))
            for name, total_scale, cost_scale in cursor.fetchall():
                check("budget_six_decimal_places:" + name, (total_scale, cost_scale), (6, 6))
    connection.close()
    summary = {"checkCount": checks, "dbtExit": completed.returncode, "platformMacroCopies": platform_copies, "scope":
        "disposable PostgreSQL; real source dbt models; no DTS API or live deployment access",
        "results": {name: item.get("status") for name, item in results.items()}, "failures": failures}
    (output / "result.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
    if failures:
        raise AssertionError(str(len(failures)) + " of " + str(checks) + " finance precision checks failed; see " + str(output / "result.json"))
    print("PASS " + str(checks) + " finance precision checks; research yuan unchanged; budget six decimals in wan-yuan")


def isolated(output: Path) -> None:
    versions = {}
    for line in (ROOT / "imgversion.conf").read_text().splitlines():
        if line.startswith("IMAGE_DBT="):
            versions["dbt"] = line.split("=", 1)[1].strip()
    for image in ("postgres:17.6", versions["dbt"]):
        subprocess.run(["docker", "image", "inspect", image], check=True, stdout=subprocess.DEVNULL)
    output.mkdir(parents=True, exist_ok=True)
    cid = subprocess.check_output(["docker", "run", "--rm", "-d", "--network", "none",
        "--security-opt", "seccomp=unconfined", "--memory", "512m",
        "--tmpfs", "/var/lib/postgresql/data:rw,nosuid,size=384m", "-e",
        "POSTGRES_PASSWORD=isolated_finance_qa", "-e", "POSTGRES_DB=qa", "postgres:17.6"], text=True).strip()
    assert re.fullmatch("[0-9a-f]{64}", cid)
    try:
        for attempt in range(40):
            ready = subprocess.run(["docker", "exec", cid, "pg_isready", "-U", "postgres", "-d", "qa"],
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            if ready.returncode == 0:
                break
            time.sleep(0.5)
        else:
            raise RuntimeError("Disposable PostgreSQL did not become ready")
        subprocess.run(["docker", "run", "--rm", "--network", "container:" + cid,
            "--security-opt", "seccomp=unconfined", "--memory", "1024m", "-v", str(ROOT) + ":/repo:ro",
            "-v", str(output.resolve()) + ":/evidence", "--entrypoint", "python", versions["dbt"],
            "/repo/builds/dts-dbt/tests/finance-numeric-precision-test.py", "--inside", "--output", "/evidence"], check=True)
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
    if args.inside:
        inside(args.output)
    else:
        isolated(args.output)
