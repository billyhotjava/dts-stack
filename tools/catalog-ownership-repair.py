#!/usr/bin/env python3
"""Preview, apply and conditionally roll back reviewed catalog responsibility repairs.

Uses the deployment's PostgreSQL container and Python standard library. Preview is read-only;
apply requires a reviewed plan with approved=true, an operator account and an append-only journal.
"""
import argparse
import datetime
import json
import os
from pathlib import Path
import subprocess
import uuid

TABLES = {"catalog_dataset": "owner", "catalog_asset_extension": "business_owner"}


def literal(value):
    return "NULL" if value is None else "'" + str(value).replace("'", "''") + "'"


def query(container, database, sql, write=False):
    options = "-c statement_timeout=10000 -c lock_timeout=3000"
    if not write:
        options += " -c default_transaction_read_only=on"
    command = ["docker", "exec", "-i", "-e", "PGOPTIONS=" + options, container,
               "sh", "-c", 'exec psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$1"', "sh", database]
    result = subprocess.run(command, input=sql, text=True, capture_output=True, check=False)
    if result.returncode:
        raise RuntimeError("Database operation failed: " + result.stderr.strip())
    return json.loads(result.stdout.strip() or "[]")


def read_rows(container, database, sql):
    return query(container, database, "SELECT coalesce(json_agg(row_to_json(r)), '[]'::json) FROM (" + sql + ") r;")


def directory(container):
    organizations = read_rows(container, "dts_admin", "SELECT id::text, name, dept_code FROM organization_node")
    users = read_rows(container, "dts_admin", "SELECT username, dept_code FROM admin_keycloak_user")
    return organizations, {user["username"]: user for user in users}


def canonical_department(organizations, value):
    if not value or not str(value).strip():
        return None
    key = str(value).strip()
    matches = [org for org in organizations if key in (org["id"], org.get("dept_code"), org.get("name"))]
    if len({org["id"] for org in matches}) != 1:
        raise ValueError("Department is unknown or ambiguous: " + key)
    org = matches[0]
    code = (org.get("dept_code") or "").strip()
    return code if code and code.isascii() and all(32 < ord(c) < 127 for c in code) else org["id"]


def proposal(row, organizations, users):
    effective_owner = row.get("effective_owner", row["owner"])
    effective_department = row.get("effective_department", row["department"])
    result = dict(row, new_owner=effective_owner, new_department=effective_department, approved=False)
    owner = (effective_owner or "").strip()
    try:
        if owner.startswith("service:") or (owner and owner not in users):
            raise ValueError("Business owner requires explicit confirmation")
        department = canonical_department(organizations, effective_department)
        if owner:
            actual = canonical_department(organizations, users[owner]["dept_code"])
            if not actual or (department and department != actual):
                raise ValueError("Owner and department require explicit confirmation")
            department = department or actual
        result["new_department"] = department
        result["status"] = "REVIEW" if department != row["department"] or effective_owner != row["owner"] else "UNCHANGED"
    except ValueError as error:
        result["status"] = "MANUAL_CONFIRMATION"
        result["reason"] = str(error)
    return result


def write_json(path, value):
    with open(path, "x", encoding="utf-8") as output:
        json.dump(value, output, ensure_ascii=False, indent=2)
        output.flush()
        os.fsync(output.fileno())


def append_journal(path, entry):
    with open(path, "a", encoding="utf-8") as output:
        output.write(json.dumps(entry, ensure_ascii=False) + "\n")
        output.flush()
        os.fsync(output.fileno())


def validated_plan(plan, organizations, users, actor):
    if actor not in users:
        raise ValueError("The audit operator must be a known platform account")
    seen = set()
    result = []
    for row in plan["rows"]:
        if row.get("approved") is not True:
            continue
        table = row["table"]
        if table not in TABLES:
            raise ValueError("Unsupported table")
        identifier = str(uuid.UUID(row["id"]))
        key = table, identifier
        if key in seen:
            raise ValueError("Duplicate asset in plan")
        seen.add(key)
        row = dict(row, id=identifier)
        owner = (row.get("new_owner") or "").strip() or None
        department = canonical_department(organizations, row.get("new_department"))
        if owner:
            if owner.startswith("service:") or owner not in users:
                raise ValueError("A reviewed owner must be a directory person")
            actual = canonical_department(organizations, users[owner]["dept_code"])
            if not actual or actual != department:
                raise ValueError("Reviewed owner does not belong to reviewed department")
        row.update(new_owner=owner, new_department=department)
        if not str(row["revision"]).isdigit():
            raise ValueError("Invalid expected database revision")
        result.append(row)
    return result


def update_sql(row, actor, rollback=False):
    table = row["table"]
    if table not in TABLES:
        raise ValueError("Unsupported table")
    column = TABLES[table]
    revision = row["applied_revision"] if rollback else row["revision"]
    if not str(revision).isdigit():
        raise ValueError("Invalid database revision")
    before_owner = row["new_owner"] if rollback else row["owner"]
    before_dept = row["new_department"] if rollback else row["department"]
    after_owner = row["owner"] if rollback else row["new_owner"]
    after_dept = row["department"] if rollback else row["new_department"]
    identifier = str(uuid.UUID(row["id"]))
    version = ", version = version + 1" if table == "catalog_dataset" else ", ownership_overridden=" + (literal(row.get("ownership_overridden", False)) + "::boolean" if rollback else "true")
    return ("WITH changed AS (UPDATE " + table + " SET " + column + "=" + literal(after_owner)
            + ", owner_dept=" + literal(after_dept) + ", last_modified_by=" + literal(actor)
            + ", last_modified_date=clock_timestamp()" + version
            + " WHERE id=" + literal(identifier) + "::uuid AND xmin::text=" + literal(revision)
            + " AND " + column + " IS NOT DISTINCT FROM " + literal(before_owner)
            + " AND owner_dept IS NOT DISTINCT FROM " + literal(before_dept)
            + " RETURNING xmin::text AS revision) SELECT coalesce(json_agg(changed),'[]'::json) FROM changed;")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["preview", "apply", "rollback"])
    parser.add_argument("--container", default="dts-stack_dts-pg_1")
    parser.add_argument("--plan")
    parser.add_argument("--journal")
    parser.add_argument("--output", required=True)
    parser.add_argument("--actor")
    args = parser.parse_args()
    if Path(args.output).exists():
        parser.error("output must be a new file")
    if args.action == "preview":
        organizations, users = directory(args.container)
        rows = []
        for table, owner_column in TABLES.items():
            if table == "catalog_dataset":
                sql = "SELECT 'catalog_dataset'::text AS table, id::text, owner, owner_dept AS department, xmin::text AS revision, null::boolean AS ownership_overridden FROM catalog_dataset"
            else:
                sql = """SELECT 'catalog_asset_extension'::text AS table, e.id::text, e.business_owner AS owner,
                    e.owner_dept AS department, e.xmin::text AS revision, e.ownership_overridden,
                    CASE WHEN e.ownership_overridden THEN e.business_owner ELSE coalesce(nullif(btrim(e.business_owner),''),d.owner,a.owner_name) END AS effective_owner,
                    CASE WHEN e.ownership_overridden THEN e.owner_dept ELSE coalesce(nullif(btrim(e.owner_dept),''),d.owner_dept) END AS effective_department
                    FROM catalog_asset_extension e LEFT JOIN catalog_dataset d ON d.id=e.legacy_dataset_id
                    LEFT JOIN om_asset_cache a ON a.id=e.om_asset_id"""
            records = read_rows(args.container, "dts_platform", sql)
            rows.extend(proposal(row, organizations, users) for row in records)
        write_json(args.output, {"batch": str(uuid.uuid4()), "created_at": datetime.datetime.now(datetime.timezone.utc).isoformat(), "rows": rows})
        print(json.dumps({"output": args.output, "counts": {state: sum(row["status"] == state for row in rows)
              for state in ["UNCHANGED", "REVIEW", "MANUAL_CONFIRMATION"]}}))
        return
    if not args.actor or not args.journal:
        parser.error("apply / rollback require --actor and --journal")
    if args.action == "apply":
        if not args.plan:
            parser.error("apply requires --plan")
        if Path(args.journal).exists():
            parser.error("apply journal must be a new file")
        organizations, users = directory(args.container)
        plan = json.loads(Path(args.plan).read_text())
        rows = validated_plan(plan, organizations, users, args.actor)
    else:
        entries = [json.loads(line) for line in Path(args.journal).read_text().splitlines() if line.strip()]
        rows = [entry["row"] for entry in entries if entry["status"] == "APPLIED"]
    results = []
    for row in rows:
        if args.action == "apply":
            append_journal(args.journal, {"status": "PENDING", "actor": args.actor, "row": row})
        changed = query(args.container, "dts_platform", update_sql(row, args.actor, args.action == "rollback"), write=True)
        if changed:
            row = dict(row, applied_revision=changed[0]["revision"])
            status = "ROLLED_BACK" if args.action == "rollback" else "APPLIED"
        else:
            status = "SKIPPED_CHANGED"
        entry = {"status": status, "actor": args.actor, "row": row}
        append_journal(args.output if args.action == "rollback" else args.journal, entry)
        results.append(entry)
    if args.action == "apply":
        write_json(args.output, results)
    elif not results:
        write_json(args.output, [])
    print(json.dumps({"action": args.action, "processed": len(results), "changed": sum(x["status"] in ("APPLIED", "ROLLED_BACK") for x in results)}))


if __name__ == "__main__":
    main()
