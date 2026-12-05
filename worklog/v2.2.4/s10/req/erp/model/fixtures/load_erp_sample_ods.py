#!/usr/bin/env python3
"""Load Yonyou ERP JSON samples into PostgreSQL API ODS tables (_dts_raw_record JSONB)."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parents[2]
SAMPLE_DIR = BASE_DIR / "demo" / "src"

TABLES = [
    ("ods_api_erp_budget_exec", "erp_budget_exec", "/nccloud/api/pim/bi/queryData", SAMPLE_DIR / "example.json"),
    ("ods_api_erp_project", "erp_project", "/nccloud/api/pim/bi/queryProject", SAMPLE_DIR / "example-project.json"),
    ("ods_api_erp_pbs", "erp_pbs", "/nccloud/api/pim/bi/queryPBS", SAMPLE_DIR / "example-pbs.json"),
]


def build_sql() -> str:
    stmts = ["BEGIN;"]
    for table, resource, endpoint, path in TABLES:
        payload = json.loads(path.read_text(encoding="utf-8"))
        rows = payload["data"]["datas"]
        stmts.append(f"""
CREATE TABLE IF NOT EXISTS public.{table} (
  id BIGSERIAL PRIMARY KEY,
  _dts_raw_record JSONB NOT NULL,
  _dts_source_system TEXT,
  _dts_source_resource TEXT,
  _dts_endpoint TEXT,
  _dts_import_time TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
  _dts_batch_id TEXT,
  _dts_execution_id TEXT,
  _dts_task_id TEXT,
  _dts_page_no INTEGER,
  _dts_record_no INTEGER,
  _dts_cursor_value TEXT,
  _dts_record_hash TEXT NOT NULL
);
TRUNCATE TABLE public.{table} RESTART IDENTITY;
""".strip())
        for idx, row in enumerate(rows, 1):
            canonical = json.dumps(row, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
            rec_hash = hashlib.sha256(f"{idx}:{canonical}".encode("utf-8")).hexdigest()
            escaped = canonical.replace("'", "''")
            stmts.append(
                f"INSERT INTO public.{table} (_dts_raw_record, _dts_source_system, _dts_source_resource, "
                f"_dts_endpoint, _dts_batch_id, _dts_execution_id, _dts_task_id, _dts_page_no, _dts_record_no, _dts_record_hash) "
                f"VALUES ('{escaped}'::jsonb, 'yonbip-erp', '{resource}', '{endpoint}', "
                f"'sample-batch-001', 'sample-exec-001', 'sample-task-001', 1, {idx}, '{rec_hash}');"
            )
    stmts.append("COMMIT;")
    return "\n".join(stmts) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--docker-pg", help="Docker container name running PostgreSQL")
    parser.add_argument("--user", default="postgres")
    parser.add_argument("--db", default="erp_model_test")
    parser.add_argument("--print-sql", action="store_true")
    args = parser.parse_args()
    sql = build_sql()
    if args.print_sql or not args.docker_pg:
        print(sql)
        return
    subprocess.run(
        ["docker", "exec", "-i", args.docker_pg, "psql", "-v", "ON_ERROR_STOP=1", "-U", args.user, "-d", args.db],
        input=sql,
        text=True,
        check=True,
    )
    print("Loaded 3 ERP API ODS tables successfully.")


if __name__ == "__main__":
    main()
