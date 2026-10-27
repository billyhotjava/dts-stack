#!/usr/bin/env python3
"""Explicit, guarded repair of imported screen database placeholders; no SQL is executed from screens."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid

FIELDS = ("components_json", "pages_json", "v2_spec_json", "variables_json", "carousel_json")
PLACEHOLDER = "{{DATABASE_ID}}"


def literal(value):
    # Every value is data, never a SQL fragment. Sessions explicitly use standard-conforming strings.
    return "'" + str(value).replace("'", "''") + "'"


def replace_bindings(value, database_id, path=""):
    changes = []
    if isinstance(value, dict):
        for key, child in value.items():
            location = path + "/" + key.replace("~", "~0").replace("/", "~1")
            if key in ("databaseId", "database_id") and child == PLACEHOLDER:
                value[key] = database_id
                changes.append(location)
            else:
                changes.extend(replace_bindings(child, database_id, location))
    elif isinstance(value, list):
        for index, child in enumerate(value):
            changes.extend(replace_bindings(child, database_id, path + "/" + str(index)))
    return changes


def patched_fields(row, database_id):
    result, changes = {}, []
    for field in FIELDS:
        raw = row.get(field)
        if raw is None or not raw.strip():
            continue
        node = json.loads(raw)
        paths = replace_bindings(node, database_id, "/" + field)
        if paths:
            result[field] = json.dumps(node, ensure_ascii=False, separators=(",", ":"))
            changes.extend(paths)
    return result, changes


def run(arguments, input_text=None):
    result = subprocess.run(arguments, input=input_text, text=True, capture_output=True, timeout=60)
    if result.returncode:
        raise RuntimeError("Command failed: " + arguments[0] + "; " + result.stderr[-1500:])
    return result.stdout.strip()


def pg_for(target, project):
    ids = run(["docker", "ps", "-q", "--filter", "label=com.docker.compose.project=" + project,
               "--filter", "label=com.docker.compose.service=dts-pg"]).splitlines()
    if len(ids) != 1:
        raise ValueError("Exactly one running formal PG container is required")
    info = json.loads(run(["docker", "inspect", ids[0]]))[0]
    labels = info["Config"]["Labels"]
    if Path(labels.get("com.docker.compose.project.working_dir", "")).resolve() != target:
        raise ValueError("PG deployment path mismatch")
    expected = str(target / "services/dts-pg/data")
    if not any(m.get("Source") == expected and m.get("Destination") == "/var/lib/postgresql/data" for m in info["Mounts"]):
        raise ValueError("PG persistent data mount mismatch")
    return ids[0]


def query(pg, sql, write=False):
    transaction = "BEGIN;" if write else "BEGIN READ ONLY;"
    text = transaction + "SET LOCAL standard_conforming_strings=on; SET LOCAL statement_timeout='30s'; SET LOCAL lock_timeout='3s';\n" + sql
    text += "\nCOMMIT;" if write else "\nROLLBACK;"
    output = run(["docker", "exec", "-i", pg, "sh", "-c",
                  'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d dts_analytics'], text)
    return json.loads(output) if output else None


def database(pg, database_id):
    row = query(pg, "SELECT jsonb_build_object('id',id,'name',name,'engine',engine,'source_id',"
                "COALESCE(details_json::jsonb->>'platformDataSourceId',details_json::jsonb->>'platform_data_source_id',"
                "details_json::jsonb#>>'{platform,dataSourceId}',details_json::jsonb#>>'{platform,id}')) "
                "FROM analytics_database WHERE id=" + str(database_id) + ";")
    if not row or not row.get("source_id"):
        raise ValueError("Database must have an explicit platform data-source identity")
    uuid.UUID(row["source_id"])
    return row


def write_evidence(path, name, value):
    data = json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n"
    with (path / name).open("x", encoding="utf-8") as handle:
        handle.write(data)
    (path / (name + ".sha256")).write_text(hashlib.sha256(data.encode()).hexdigest() + "\n")


def read_evidence(path, name):
    file = path / name
    if file.is_symlink() or path.is_symlink() or file.stat().st_uid != 0 or file.stat().st_mode & 0o077:
        raise ValueError("Evidence must be a root-owned private regular file")
    data = file.read_bytes()
    if hashlib.sha256(data).hexdigest() != (path / (name + ".sha256")).read_text().strip():
        raise ValueError("Evidence checksum mismatch")
    return json.loads(data)


def prepare(pg, target, project, screen_ids, database_id):
    selected = database(pg, database_id)
    ids = ",".join(str(i) for i in screen_ids)
    rows = query(pg, "SELECT COALESCE(jsonb_agg(to_jsonb(s) ORDER BY id),'[]'::jsonb) FROM analytics_screen s WHERE id IN (" + ids + ");")
    if len(rows) != len(screen_ids) or any(row["archived"] for row in rows):
        raise ValueError("Every selected screen must exist and be unarchived")
    items = []
    for row in rows:
        fields, paths = patched_fields(row, database_id)
        if not paths:
            raise ValueError("Screen " + str(row["id"]) + " has no exact database placeholder to repair")
        versions = query(pg, "SELECT COALESCE(jsonb_agg(to_jsonb(v)),'[]'::jsonb) FROM analytics_screen_version v "
                         "WHERE current_published AND screen_id=" + str(row["id"]) + ";")
        republish = [v["id"] for v in versions if patched_fields(v, database_id)[1]]
        items.append({"before": row, "fields": fields, "paths": paths, "published_versions_requiring_republish": republish})
    return {"schema": 1, "target": str(target), "project": project, "database": selected, "items": items}


def apply_sql(plan, rollback=False):
    db = plan["database"]
    identity = "COALESCE(details_json::jsonb->>'platformDataSourceId',details_json::jsonb->>'platform_data_source_id',details_json::jsonb#>>'{platform,dataSourceId}',details_json::jsonb#>>'{platform,id}')"
    statements = ["DO $identity$ BEGIN PERFORM 1 FROM analytics_database WHERE id=" + str(int(db["id"])) +
                  " AND " + identity + "=" + literal(db["source_id"]) + " AND engine=" + literal(db["engine"]) +
                  " FOR SHARE; IF NOT FOUND THEN RAISE EXCEPTION 'Database source identity changed'; END IF; END $identity$;"]
    for item in plan["items"]:
        expected = item["after"] if rollback else item["before"]
        fields = {f: item["before"].get(f) for f in item["fields"]} if rollback else item["fields"]
        screen_id = int(expected["id"])
        compared = dict(expected)
        row_expression = "to_jsonb(s)"
        if rollback:
            # Background derivation does not edit content or updated_at. Keep any higher classification.
            metadata = ("classification", "manual_classification_floor", "classification_snapshot_id",
                        "classification_snapshot_version", "classification_derived_at", "classification_evidence_json")
            for field in metadata:
                compared.pop(field, None)
            row_expression += " - ARRAY[" + ",".join(literal(field) for field in metadata) + "]::text[]"
        guard = "id=" + str(screen_id) + " AND NOT archived AND (" + row_expression + ")=" + literal(json.dumps(compared, ensure_ascii=False)) + "::jsonb"
        statements.append("DO $guard$ BEGIN PERFORM 1 FROM analytics_screen s WHERE " + guard +
                          " FOR UPDATE; IF NOT FOUND THEN RAISE EXCEPTION 'Screen content or classification changed; preview again'; END IF; END $guard$;")
        setters = [field + "=" + ("NULL" if value is None else literal(value)) for field, value in fields.items()]
        setters += ["updated_at=clock_timestamp()", "classification_snapshot_id=NULL", "classification_snapshot_version=NULL",
                    "classification_derived_at=NULL", "classification_evidence_json=NULL"]
        request_id = "upgrade:screen-bindings:" + str(uuid.uuid4())
        statements.append("WITH previous AS MATERIALIZED (SELECT to_jsonb(s) AS value FROM analytics_screen s WHERE id=" + str(screen_id) +
                          " FOR UPDATE), changed AS (UPDATE analytics_screen s SET " + ",".join(setters) + " FROM previous WHERE s.id=" + str(screen_id) +
                          " RETURNING to_jsonb(s) AS value) INSERT INTO analytics_screen_audit_log(screen_id,actor_id,action,before_json,after_json,request_id,created_at) "
                          "SELECT " + str(screen_id) + ",NULL,'UPDATE',previous.value::text,changed.value::text," + literal(request_id) + ",clock_timestamp() FROM previous CROSS JOIN changed;")
    ids = ",".join(str(int(item["before"]["id"])) for item in plan["items"])
    statements.append("SELECT jsonb_agg(to_jsonb(s) ORDER BY id) FROM analytics_screen s WHERE id IN (" + ids + ");")
    return "\n".join(statements)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("preview", "apply", "rollback"))
    parser.add_argument("--target", default="/data/dts-stack")
    parser.add_argument("--project")
    parser.add_argument("--screen", action="append", type=int, default=[])
    parser.add_argument("--database-id", type=int)
    parser.add_argument("--from-evidence", type=Path)
    parser.add_argument("--output", required=True, type=Path, help="NEW private evidence directory outside deployment")
    parser.add_argument("--yes", action="store_true")
    args = parser.parse_args()
    os.umask(0o077)
    if os.geteuid() != 0:
        parser.error("Run as root")
    target = Path(args.target)
    if not target.is_absolute() or not target.is_dir() or target.resolve() != target or target == Path("/"):
        parser.error("Target must be a canonical existing deployment directory")
    output = args.output
    if not output.is_absolute() or output.resolve() != output or output.exists() or output.is_symlink() or output == target or target in output.parents or output in target.parents:
        parser.error("Output must be a new canonical directory outside deployment and its parents")
    project = args.project or target.name
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", project):
        parser.error("Invalid Compose project")
    if args.mode != "preview" and not args.yes:
        parser.error("Apply/rollback requires --yes after reviewing the plan; freeze screen edits first")
    pg = pg_for(target, project)
    if args.mode == "preview":
        if not args.screen or len(set(args.screen)) != len(args.screen) or len(args.screen) > 100 or min(args.screen) <= 0 or not args.database_id or args.database_id <= 0:
            parser.error("Supply 1..100 distinct positive --screen IDs and an explicit positive --database-id")
        plan = prepare(pg, target, project, args.screen, args.database_id)
        output.mkdir(mode=0o700, parents=True)
        write_evidence(output, "plan.json", plan)
        for item in plan["items"]:
            print("screen=" + str(item["before"]["id"]) + " database=" + str(args.database_id) + " bindings=" + str(len(item["paths"])) +
                  " republish_versions=" + str(item["published_versions_requiring_republish"]))
        print("PREVIEW ONLY; plan=" + str(output / "plan.json"))
        return
    if not args.from_evidence or args.screen or args.database_id:
        parser.error("Apply/rollback accepts only --from-evidence, never a replacement mapping")
    name = "applied.json" if args.mode == "rollback" else "plan.json"
    plan = read_evidence(args.from_evidence, name)
    if plan["target"] != str(target) or plan["project"] != project or database(pg, int(plan["database"]["id"])) != plan["database"]:
        raise ValueError("Plan deployment or database identity changed")
    # Recompute the allowlisted patch; evidence cannot request arbitrary column or query changes.
    for item in plan["items"]:
        fields, paths = patched_fields(item["before"], int(plan["database"]["id"]))
        if fields != item["fields"] or paths != item["paths"]:
            raise ValueError("Plan mapping is invalid")
    output.mkdir(mode=0o700, parents=True)
    write_evidence(output, "input.json", plan)  # Durable before-image before any mutation.
    after = query(pg, apply_sql(plan, args.mode == "rollback"), write=True)
    by_id = {row["id"]: row for row in after}
    for item in plan["items"]:
        item["after"] = by_id[item["before"]["id"]]
    write_evidence(output, "rolled-back.json" if args.mode == "rollback" else "applied.json", plan)
    print("PASS " + args.mode + "; evidence=" + str(output) + "; snapshots will be recomputed without lowering existing classification")
    if args.mode == "apply" and any(item["published_versions_requiring_republish"] for item in plan["items"]):
        print("ACTION: publish repaired drafts through the existing application workflow; historical versions were preserved")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as failure:
        print("STOP screen bindings: " + str(failure), file=sys.stderr)
        sys.exit(1)
