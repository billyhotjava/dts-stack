#!/usr/bin/env python3
"""Execute an approved immutable input plan; never receive credentials outside the tmpfs lease."""

from __future__ import annotations

from datetime import datetime, timezone
from contextlib import closing
import hashlib
import json
import math
from pathlib import Path
import re
import signal
import subprocess
import sys
import time
from uuid import UUID

import psycopg2
from psycopg2 import sql
import yaml


class PlanFailure(RuntimeError):
    def __init__(self, code: str, message: str):
        super().__init__(message)
        self.code = code


def require(condition, code, message):
    if not condition:
        raise PlanFailure(code, message)


def integer(value, maximum=9223372036854775807, minimum=0):
    require(type(value) is int and minimum <= value <= maximum, "MODEL_RUN_PLAN_INVALID", "Invalid execution budget or row receipt")
    return value


def name(value):
    require(isinstance(value, str) and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{0,62}", value),
            "MODEL_RUN_PLAN_INVALID", "Invalid relation identity")
    return value


def utc(value):
    require(isinstance(value, str), "MODEL_RUN_PLAN_INVALID", "Missing plan time")
    result = datetime.fromisoformat(value.replace("Z", "+00:00"))
    require(result.tzinfo is not None, "MODEL_RUN_PLAN_INVALID", "Plan time must include a timezone")
    return result


def read_json(path, limit=1048576):
    require(path.is_file() and not path.is_symlink() and path.stat().st_size <= limit,
            "MODEL_RUN_PLAN_INVALID", "Approved plan file is missing or too large")
    return json.loads(path.read_text(encoding="utf-8"))


def verify_project(project):
    require(project.is_dir() and not project.is_symlink(), "MODEL_RUN_PLAN_INVALID", "Invalid scoped project directory")
    expected = project.name.removeprefix("candidate-")
    require(re.fullmatch(r"[0-9a-f]{64}", expected), "MODEL_RUN_PLAN_INVALID", "Invalid scoped project")
    paths = list(project.rglob("*"))
    require(not any(p.is_symlink() for p in paths), "MATERIALIZATION_BUNDLE_CONFLICT", "Scoped project contains a symbolic link")
    digest = hashlib.sha256()
    total = 0
    for path in sorted((p for p in paths if p.is_file()), key=lambda p: p.relative_to(project).as_posix().encode("utf-16-be")):
        relative = path.relative_to(project)
        if path.name == ".dts-active" or relative.parts[0] in {"target", "logs"}:
            continue
        require(path.stat().st_size <= 5 * 1024 * 1024, "MATERIALIZATION_BUNDLE_CONFLICT", "Scoped file exceeds its limit")
        digest.update(relative.as_posix().encode("utf-8"))
        digest.update(b"\0")
        with path.open("rb") as stream:
            for block in iter(lambda: stream.read(65536), b""):
                total += len(block)
                require(total <= 100 * 1024 * 1024, "MATERIALIZATION_BUNDLE_CONFLICT", "Scoped project exceeds its limit")
                digest.update(block)
        digest.update(b"\0")
    require(digest.hexdigest() == expected, "MATERIALIZATION_BUNDLE_CONFLICT", "Scoped project checksum does not match")


def profile(directory, target_name=None):
    path = directory / "profiles.yml"
    require(path.is_file() and not path.is_symlink() and path.stat().st_size <= 65536,
            "DBT_RUNTIME_PROFILE_INVALID", "Managed profile is unavailable")
    document = yaml.safe_load(path.read_text(encoding="utf-8"))
    require(isinstance(document, dict) and len(document) == 1, "DBT_RUNTIME_PROFILE_INVALID", "Managed profile identity is ambiguous")
    root = next(iter(document.values()))
    selected = target_name or root.get("target")
    config = root.get("outputs", {}).get(selected)
    require(isinstance(config, dict) and config.get("type") == "postgres", "DBT_RUNTIME_PROFILE_INVALID", "Unsupported managed profile")
    expected = "dts_model_" + UUID(directory.name).hex
    require(config.get("application_name") == expected, "DBT_RUNTIME_PROFILE_INVALID", "Profile has no execution-scoped database identity")
    return config


def connect(config, seconds, readonly=False, control=False):
    connection = psycopg2.connect(host=config["host"], port=config["port"],
        dbname=config.get("dbname", config.get("database")), user=config["user"], password=config["password"],
        connect_timeout=min(seconds, 5), application_name=("dts_control_" + config["application_name"][10:]) if control else config["application_name"],
        options=f"-c statement_timeout={seconds * 1000} -c lock_timeout={min(seconds, 5) * 1000}")
    connection.set_session(isolation_level="REPEATABLE READ", readonly=readonly, autocommit=False)
    return connection


def is_table_snapshot(fact):
    return fact.get("inputScope") == "TABLE_SNAPSHOT"


def batch_predicate(fact):
    return sql.SQL("{}::text=%s and {}::text=%s").format(sql.Identifier("_dts_task_id"), sql.Identifier("_dts_batch_id")), (str(fact["taskId"]), fact["batchId"])


def verify_source_identity(cursor, fact):
    if is_table_snapshot(fact):
        expected = integer(fact.get("objectId"), 4294967295, 1)
        digest = fact.get("columnDigest")
        require(isinstance(digest, str) and re.fullmatch(r"[0-9a-f]{32}", digest),
                "MODEL_RUN_PLAN_INVALID", "Missing table snapshot column digest")
        schema, table = name(fact["schemaName"]), name(fact["tableName"])
        cursor.execute("""select c.oid::bigint, md5(jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,
                           a.attidentity,a.attgenerated,pg_get_expr(d.adbin,d.adrelid)) order by a.attnum)::text)
            from pg_class c join pg_namespace n on n.oid=c.relnamespace join pg_attribute a on a.attrelid=c.oid
            left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
            where n.nspname=%s and c.relname=%s and c.relkind in ('r','p')
            and a.attnum>0 and not a.attisdropped group by c.oid""", (schema, table))
        require(cursor.fetchone() == (expected, digest), "MODEL_RUN_INPUT_OBJECT_CHANGED", "Input relation was replaced; create a new plan")
        return
    if fact.get("objectId") is None:
        return
    expected = integer(fact["objectId"], 4294967295, 1)
    schema, table = name(fact["schemaName"]), name(fact["tableName"])
    cursor.execute("select c.oid::bigint from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=%s and c.relname=%s", (schema, table))
    require(cursor.fetchone()[0] == expected, "MODEL_RUN_INPUT_OBJECT_CHANGED", "Input relation was replaced; create a new plan")


def verify_table_snapshot_digest(cursor, fact, relation_schema, relation_table, actual_rows):
    batch_id = fact.get("batchId")
    oid = integer(fact.get("objectId"), 4294967295, 1)
    digest = fact.get("columnDigest")
    require(isinstance(digest, str) and re.fullmatch(r"[0-9a-f]{32}", digest),
            "MODEL_RUN_PLAN_INVALID", "Missing table snapshot column digest")
    if isinstance(batch_id, str) and batch_id.startswith("table-snapshot:v1:"):
        cursor.execute(sql.SQL(
            "select coalesce({}::text,''), coalesce({}::text,''), count(*) from {}.{} group by 1, 2 limit 10001"
        ).format(sql.Identifier("_dts_task_id"), sql.Identifier("_dts_batch_id"),
                 sql.Identifier(relation_schema), sql.Identifier(relation_table)))
        groups = cursor.fetchall()
        require(len(groups) <= 10000, "MODEL_RUN_INPUT_BATCH_CHANGED", "Table snapshot batch count exceeded limit; create a new plan")
        groups.sort(key=lambda row: (row[0], row[1]))
        total = sum(row[2] for row in groups)
        require(total == actual_rows, "MODEL_RUN_INPUT_BATCH_CHANGED", "Table snapshot rows changed; create a new plan")
        parts = [f"{oid}:{digest}:{total}"]
        for task_text, batch_text, count in groups:
            parts.append(f"{task_text}\0{batch_text}\0{count}")
        computed = "table-snapshot:v1:" + hashlib.sha256("\n".join(parts).encode("utf-8")).hexdigest()[:32]
        require(computed == batch_id, "MODEL_RUN_INPUT_BATCH_CHANGED", "Table snapshot contents changed; create a new plan")
    elif isinstance(batch_id, str) and batch_id.startswith("table-snapshot:r1:"):
        computed = "table-snapshot:r1:" + hashlib.sha256(f"{oid}:{digest}:{actual_rows}".encode("utf-8")).hexdigest()[:32]
        require(computed == batch_id, "MODEL_RUN_INPUT_BATCH_CHANGED", "Table snapshot contents changed; create a new plan")
    else:
        raise PlanFailure("MODEL_RUN_PLAN_INVALID", "Invalid table snapshot digest")


def verify_counts(connection, facts, maximum):
    total = 0
    with connection.cursor() as cursor:
        for fact in facts:
            verify_source_identity(cursor, fact)
            expected = integer(fact["committedRows"])
            require(expected <= maximum - total, "MODEL_RUN_INPUT_BUDGET_EXCEEDED", "Committed inputs exceed the approved budget")
            schema, table = name(fact["schemaName"]), name(fact["tableName"])
            if is_table_snapshot(fact):
                cursor.execute(sql.SQL("select count(*) from (select 1 from {}.{} limit %s) bounded").format(
                    sql.Identifier(schema), sql.Identifier(table)), (min(expected + 1, 9223372036854775807),))
                actual = cursor.fetchone()[0]
                require(actual == expected, "MODEL_RUN_INPUT_BATCH_CHANGED", "Table snapshot rows changed; create a new plan")
                verify_table_snapshot_digest(cursor, fact, schema, table, actual)
            else:
                predicate, values = batch_predicate(fact)
                cursor.execute(sql.SQL("select count(*) from (select 1 from {}.{} where ").format(
                    sql.Identifier(schema), sql.Identifier(table))
                    + predicate + sql.SQL(" limit %s) bounded"), (*values, min(expected + 1, 9223372036854775807)))
                actual = cursor.fetchone()[0]
                require(actual == expected, "MODEL_RUN_INPUT_BATCH_CHANGED", "Committed batch rows changed; create a new plan")
            total += actual
    return total


def lock_upstreams(cursor, plan):
    # Lock every fixed input before the first repeatable-read snapshot query, even when a receipt lacks an OID.
    relations = {(name(fact["schemaName"]), name(fact["tableName"])) for fact in plan["inputs"]}
    relations.update((name(item["schemaName"]), name(item["identifier"])) for item in plan.get("upstreams", []))
    if relations:
        cursor.execute(sql.SQL("lock table ") + sql.SQL(",").join(sql.SQL("{}.{}").format(sql.Identifier(schema), sql.Identifier(table))
                       for schema, table in sorted(relations)) + sql.SQL(" in access share mode"))


def verify_upstream_receipts(cursor, plan, tenant):
    for item in plan.get("upstreams", []):
        confirmed = item.get("confirmedTable")
        if confirmed:
            cursor.execute("""select c.oid::bigint, md5(jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,
                               a.attidentity,a.attgenerated,pg_get_expr(d.adbin,d.adrelid)) order by a.attnum)::text)
                from pg_class c join pg_namespace n on n.oid=c.relnamespace join pg_attribute a on a.attrelid=c.oid
                left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                where current_database()=%s and n.nspname=%s and c.relname=%s and c.relkind='r'
                and a.attnum>0 and not a.attisdropped group by c.oid""",
                (item["databaseName"], item["schemaName"], item["identifier"]))
            require(cursor.fetchone() == (confirmed["objectId"], confirmed["columnDigest"]),
                    "MODEL_RUN_UPSTREAM_DATA_CHANGED", "Confirmed ODS relation changed after planning")
            continue
        pin = item["pin"]
        cursor.execute("""select count(*) from __dts_control.model_data_receipt where tenant_id=%s and environment=%s
            and execution_target_key=%s and model_spec_id=%s and model_revision=%s and model_checksum=%s
            and implementation_revision=%s and implementation_checksum=%s and dbt_unique_id=%s
            and run_group_id=%s and plan_checksum=%s and database_name=%s and schema_name=%s and identifier=%s and committed_at=%s""",
            (tenant, plan["environment"], plan["targetKey"], pin["modelSpecId"], pin["modelRevision"], pin["modelChecksum"],
             pin["implementationRevision"], pin["implementationChecksum"], pin["dbtUniqueId"], item["dataRunGroupId"],
             item["receiptChecksum"], item["databaseName"], item["schemaName"], item["identifier"], utc(item["committedAt"])))
        require(cursor.fetchone()[0] == 1, "MODEL_RUN_UPSTREAM_DATA_CHANGED", "Upstream data version changed after planning")


def require_complete_batch(cursor, fact):
    schema, table = name(fact["schemaName"]), name(fact["tableName"])
    predicate, values = batch_predicate(fact)
    cursor.execute(sql.SQL("select exists(select 1 from {} where (").format(sql.Identifier(schema, table))
                   + predicate + sql.SQL(") is not true limit 1)"), values)
    require(not cursor.fetchone()[0], "MODEL_RUN_INITIALIZE_INPUT_INCOMPLETE",
            f"Initialization input {schema}.{table} contains rows outside the approved batch")


def prepare_inputs(config, plan, schema, tenant):
    request = plan["request"]
    budget = request["budget"]
    maximum = integer(budget["maxInputRows"], minimum=1)
    facts = plan["inputs"]
    committed_counts = [integer(fact["committedRows"]) for fact in facts]
    require(sum(committed_counts) <= maximum, "MODEL_RUN_INPUT_BUDGET_EXCEEDED", "Committed inputs exceed the approved budget")
    initialize = request["mode"] == "INITIALIZE"
    require_whole_table = initialize and request.get("initializeFromSelectedBatches") is not True
    has_table_snapshots = any(is_table_snapshot(fact) for fact in facts)
    with closing(connect(config, integer(budget["timeoutSeconds"], 86400, 1))) as connection, connection:
        with connection.cursor() as cursor:
            lock_upstreams(cursor, plan)
            if initialize or has_table_snapshots:
                # PostgreSQL rejects a query affected by row-level security instead of silently filtering it.
                cursor.execute("set local row_security=off")
            verify_upstream_receipts(cursor, plan, tenant)
            cursor.execute("select exists(select 1 from pg_namespace where nspname=%s)", (schema,))
            require(not cursor.fetchone()[0], "MODEL_RUN_INPUT_SNAPSHOT_EXISTS", "Previous snapshot needs confirmed cleanup before retry")
            for fact in facts:
                verify_source_identity(cursor, fact)
                if require_whole_table and not is_table_snapshot(fact):
                    require_complete_batch(cursor, fact)
            cursor.execute(sql.SQL("create schema {} authorization current_user").format(sql.Identifier(schema)))
            cursor.execute(sql.SQL("revoke all on schema {} from public").format(sql.Identifier(schema)))
            total = 0
            source_rows = {}
            upstream_rows = {}
            for fact, expected in zip(facts, committed_counts, strict=True):
                output = "input_" + UUID(fact["sourceBindingId"]).hex
                if is_table_snapshot(fact):
                    cursor.execute(
                        sql.SQL("create table {}.{} as select * from {}.{} limit %s").format(
                            sql.Identifier(schema), sql.Identifier(output),
                            sql.Identifier(name(fact["schemaName"])), sql.Identifier(name(fact["tableName"]))),
                        (min(maximum - total + 1, 9223372036854775807),))
                    cursor.execute(sql.SQL("select count(*) from {}.{}").format(sql.Identifier(schema), sql.Identifier(output)))
                    actual = cursor.fetchone()[0]
                    require(actual == expected, "MODEL_RUN_INPUT_BATCH_CHANGED", "Table snapshot rows changed; create a new plan")
                    verify_table_snapshot_digest(cursor, fact, schema, output, actual)
                else:
                    predicate, values = batch_predicate(fact)
                    statement = sql.SQL("create table {}.{} as select * from {}.{} where ").format(
                        sql.Identifier(schema), sql.Identifier(output), sql.Identifier(name(fact["schemaName"])), sql.Identifier(name(fact["tableName"])))
                    cursor.execute(statement + predicate + sql.SQL(" limit %s"), (*values, min(maximum - total + 1, 9223372036854775807)))
                    cursor.execute(sql.SQL("select count(*) from {}.{}").format(sql.Identifier(schema), sql.Identifier(output)))
                    actual = cursor.fetchone()[0]
                    require(actual == expected, "MODEL_RUN_INPUT_BATCH_CHANGED", "Committed batch rows changed; create a new plan")
                total += actual
                source_rows[fact["sourceBindingId"]] = actual
            for item in plan.get("upstreams", []):
                output = "upstream_" + UUID(item["pin"]["modelSpecId"]).hex
                cursor.execute(sql.SQL("create table {}.{} as select * from {}.{} limit %s").format(
                    sql.Identifier(schema), sql.Identifier(output), sql.Identifier(name(item["schemaName"])), sql.Identifier(name(item["identifier"]))),
                    (min(maximum - total + 1, 9223372036854775807),))
                cursor.execute(sql.SQL("select count(*) from {}.{}").format(sql.Identifier(schema), sql.Identifier(output)))
                count = cursor.fetchone()[0]
                require(count <= maximum - total, "MODEL_RUN_INPUT_BUDGET_EXCEEDED", "Upstream snapshot exceeds the remaining input budget")
                total += count
                upstream_rows[item["pin"]["modelSpecId"]] = count
            cursor.execute(sql.SQL("revoke all on all tables in schema {} from public").format(sql.Identifier(schema)))
    return {"inputRows": total, "sourceRows": source_rows, "upstreamRows": upstream_rows}


def prepare_data_receipts(config):
    # The hook writes one data-version marker in the very same dbt transaction as the model.
    with closing(connect(config, 5, control=True)) as connection, connection:
        with connection.cursor() as cursor:
            cursor.execute("select pg_advisory_xact_lock(hashtext(current_database()),hashtext('__dts_control.model_data_receipt'))")
            cursor.execute("create schema if not exists __dts_control authorization current_user")
            cursor.execute("select nspowner=(select oid from pg_roles where rolname=current_user) from pg_namespace where nspname='__dts_control'")
            require(cursor.fetchone()[0], "MODEL_DATA_RECEIPT_OWNER_INVALID", "Runtime control schema belongs to another database role")
            cursor.execute("revoke all on schema __dts_control from public")
            cursor.execute("""create table if not exists __dts_control.model_data_receipt (
                tenant_id text not null, environment text not null, execution_target_key text not null,
                model_spec_id uuid not null, model_revision integer not null, model_checksum varchar(64) not null,
                implementation_revision integer not null, implementation_checksum varchar(64) not null, dbt_unique_id text not null,
                run_group_id uuid not null, plan_checksum varchar(64) not null, invocation_id uuid not null,
                database_name text not null, schema_name text not null, identifier text not null, committed_at timestamptz not null,
                primary key(tenant_id,environment,execution_target_key,model_spec_id))""")
            cursor.execute("revoke all on __dts_control.model_data_receipt from public")


def cleanup(config, schema, terminate=False):
    with closing(connect(config, 5, control=True)) as connection, connection:
        if terminate:
            with connection.cursor() as cursor:
                cursor.execute("select pid from pg_stat_activity where application_name=%s and usename=current_user and datname=current_database() and pid<>pg_backend_pid()",
                               (config["application_name"],))
                pids = [row[0] for row in cursor.fetchall()]
                for pid in pids:
                    cursor.execute("select pg_terminate_backend(%s)", (pid,))
                    cursor.fetchone()  # The backend may already have exited; the activity poll confirms termination.
            deadline = time.monotonic() + 5
            while True:
                with connection.cursor() as cursor:
                    cursor.execute("select pg_stat_clear_snapshot()")
                    cursor.execute("select count(*) from pg_stat_activity where application_name=%s and usename=current_user and datname=current_database() and pid<>pg_backend_pid()",
                                   (config["application_name"],))
                    if cursor.fetchone()[0] == 0:
                        break
                require(time.monotonic() < deadline, "DBT_MANAGED_STOP_UNCONFIRMED", "Database execution is still active")
                time.sleep(0.1)
        with connection.cursor() as cursor:
            cursor.execute(sql.SQL("drop schema if exists {} cascade").format(sql.Identifier(schema)))


def trial(config, project, document, group):
    plan = document["plan"]
    budget = plan["request"]["budget"]
    started = datetime.now(timezone.utc)
    results = []
    with closing(connect(config, integer(budget["timeoutSeconds"], 86400, 1), readonly=True)) as connection, connection:
        with connection.cursor() as cursor:
            lock_upstreams(cursor, plan)
            if any(is_table_snapshot(fact) for fact in plan["inputs"]):
                cursor.execute("set local row_security=off")
            verify_upstream_receipts(cursor, plan, document["tenantId"])
        rows = verify_counts(connection, plan["inputs"], integer(budget["maxInputRows"], minimum=1))
        upstream_rows = {}
        with connection.cursor() as cursor:
            for item in plan.get("upstreams", []):
                remaining = integer(budget["maxInputRows"], minimum=1) - rows
                cursor.execute(sql.SQL("select count(*) from (select 1 from {}.{} limit %s) bounded").format(
                    sql.Identifier(name(item["schemaName"])), sql.Identifier(name(item["identifier"]))),
                    (min(remaining + 1, 9223372036854775807),))
                count = cursor.fetchone()[0]
                require(count <= remaining, "MODEL_RUN_INPUT_BUDGET_EXCEEDED", "Upstream trial input exceeds the approved budget")
                rows += count
                upstream_rows[item["pin"]["modelSpecId"]] = count
        for item in document["trialQueries"]:
            path = project / item["path"]
            require(path.resolve().is_relative_to(project.resolve()), "MODEL_RUN_PLAN_INVALID", "Trial query escapes the scoped project")
            query = read_json(path, 5 * 1024 * 1024)["sql"]
            with connection.cursor() as cursor:
                cursor.execute("explain (analyze true, format json, timing false, summary true) " + query)
                explained = cursor.fetchone()[0]
            require(isinstance(explained, list) and len(explained) == 1, "MODEL_RUN_PLAN_INVALID", "Trial did not return execution evidence")
            actual = explained[0]["Plan"]["Actual Rows"]
            integer(actual)
            require(actual <= budget["maxOutputRowsPerModel"], "MODEL_RUN_OUTPUT_BUDGET_EXCEEDED", "Trial output exceeds the approved budget")
            elapsed = explained[0]["Execution Time"]
            require(type(elapsed) in (float, int) and math.isfinite(elapsed) and elapsed >= 0,
                    "MODEL_RUN_PLAN_INVALID", "Trial timing evidence is invalid")
            results.append({"modelSpecId": item["modelSpecId"], "actualRows": actual, "executionMillis": elapsed})
        connection.rollback()
    root = Path("/opt/dbt/.dts-run-artifacts")
    target = root / str(UUID(group))
    require(not root.is_symlink() and not target.is_symlink(), "MODEL_RUN_PLAN_INVALID", "Invalid trial output directory")
    target.mkdir(parents=True, exist_ok=True)
    payload = {"schemaVersion": 1, "pipelineRunGroupId": group, "planId": plan["id"], "planChecksum": plan["checksum"],
               "status": "SUCCEEDED", "inputRows": rows, "startedAt": started.isoformat(),
               "finishedAt": datetime.now(timezone.utc).isoformat(), "results": results, "upstreamRows": upstream_rows}
    temporary = target / ".trial-results.json"
    require(not temporary.is_symlink(), "MODEL_RUN_PLAN_INVALID", "Invalid trial result temporary file")
    temporary.write_text(json.dumps(payload, allow_nan=False), encoding="utf-8")
    temporary.replace(target / "trial_results.json")


def cancelled(_signum, _frame):
    raise PlanFailure("MODEL_RUN_CANCELLED", "Managed execution was cancelled")


def execute(args):
    require(len(args) >= 9 and args[7] == "--", "MODEL_RUN_PLAN_INVALID", "Invalid planned execution arguments")
    profile_path, project_path, group, identifier, checksum, mode, target_name = args[:7]
    UUID(group)
    UUID(identifier)
    project = Path(project_path)
    verify_project(project)
    document = read_json(project / ".dts-runtime/run-plan.json")
    plan = document["plan"]
    request = plan["request"]
    require(document.get("schemaVersion") == 1 and plan["id"] == identifier and plan["checksum"] == checksum
            and request["mode"] == mode and document.get("pipelineRunGroupId") == group
            and isinstance(document.get("tenantId"), str) and document["tenantId"].strip(),
            "MODEL_RUN_PLAN_INVALID", "Approved plan identity does not match")
    require(datetime.now(timezone.utc) < utc(plan["expiresAt"]), "MODEL_RUN_PLAN_EXPIRED", "Plan expired before execution started")
    selected_batches_are_complete = request.get("initializeFromSelectedBatches", False)
    require(type(selected_batches_are_complete) is bool and
            (not selected_batches_are_complete or (mode == "INITIALIZE" and request.get("sources") and plan.get("inputs"))),
            "MODEL_RUN_PLAN_INVALID", "A selected-batch snapshot requires approved inputs and full initialization")
    if mode == "INITIALIZE":
        require(request.get("outputRange") is None and all(source.get("range") is None for source in request["sources"]),
                "MODEL_RUN_PLAN_INVALID", "Full initialization cannot restrict the input or output date range")
    if mode == "INCREMENTAL":
        require(all(not is_table_snapshot(fact) for fact in plan.get("inputs", [])),
                "MODEL_RUN_PLAN_INVALID", "Incremental run requires single committed input batches")
    config = profile(Path(profile_path), target_name)
    target = plan["target"]
    require(config.get("dbname", config.get("database")) == target["database"] and config.get("schema", "public") == target["schema"],
            "MODEL_RUN_PLAN_TARGET_CHANGED", "Managed profile target changed after planning")
    require(mode in {"TRIAL", "INITIALIZE", "INCREMENTAL", "BACKFILL"}, "MODEL_RUN_PLAN_INVALID", "Unknown operation mode")
    for fact in plan["inputs"]:
        require(fact["dataSourceId"] == target["dataSourceId"], "MODEL_RUN_PLAN_TARGET_CHANGED", "Input belongs to another target")
    signal.signal(signal.SIGTERM, cancelled)
    signal.signal(signal.SIGINT, cancelled)
    if mode == "TRIAL":
        trial(config, project, document, group)
        return 0
    schema = name("__dts_plan_" + UUID(identifier).hex)
    try:
        started = datetime.now(timezone.utc)
        inputs = prepare_inputs(config, plan, schema, document["tenantId"])
        prepare_data_receipts(config)
        write_input_receipt(group, plan, started, inputs)
        result = subprocess.run(args[8:], check=False)
    except BaseException as failure:
        # Execution boundary: stop only this lease's database backends; cleanup cannot erase the original failure.
        try:
            cleanup(config, schema, terminate=True)
        except (psycopg2.Error, PlanFailure) as cleanup_failure:
            failure.add_note("Managed database cleanup was not confirmed: " + type(cleanup_failure).__name__)
        raise
    cleanup(config, schema, terminate=True)
    return result.returncode


def write_input_receipt(group, plan, started, inputs):
    root = Path("/opt/dbt/.dts-run-artifacts")
    directory = root / str(UUID(group))
    require(not root.is_symlink() and not directory.is_symlink(), "MODEL_RUN_PLAN_INVALID", "Invalid input receipt directory")
    directory.mkdir(parents=True, exist_ok=True)
    payload = {"schemaVersion": 1, "pipelineRunGroupId": group, "planId": plan["id"], "planChecksum": plan["checksum"],
               "startedAt": started.isoformat(), "finishedAt": datetime.now(timezone.utc).isoformat(), **inputs}
    content = json.dumps(payload, allow_nan=False)
    require(len(content.encode("utf-8")) <= 1048576, "MODEL_RUN_PLAN_INVALID", "Input receipt exceeds its budget")
    temporary = directory / ".input-receipt.json"
    final = directory / "input_receipt.json"
    require(not temporary.is_symlink() and not final.is_symlink(), "MODEL_RUN_PLAN_INVALID", "Invalid input receipt file")
    temporary.write_text(content, encoding="utf-8")
    temporary.replace(final)


def main():
    try:
        if len(sys.argv) == 4 and sys.argv[1] == "stop":
            cleanup(profile(Path(sys.argv[2])), name("__dts_plan_" + UUID(sys.argv[3]).hex), terminate=True)
            return 0
        return execute(sys.argv[1:])
    except PlanFailure as failure:
        print(json.dumps({"status": "FAILED", "code": failure.code, "message": str(failure)}), file=sys.stderr)
        return 143 if failure.code == "MODEL_RUN_CANCELLED" else 65
    except (psycopg2.Error, OSError, ValueError, yaml.YAMLError) as failure:
        # No driver message or YAML excerpt: either can contain credentials or source values.
        print(json.dumps({"status": "FAILED", "code": "MODEL_RUN_EXECUTION_FAILED", "errorType": type(failure).__name__}), file=sys.stderr)
        return 65


if __name__ == "__main__":
    sys.exit(main())
