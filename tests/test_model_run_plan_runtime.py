"""F3 managed input snapshots: fixed batches, physical identity and rollback."""

import importlib.util
import os
from datetime import datetime, timedelta, timezone
from pathlib import Path
import unittest
from unittest.mock import Mock, patch
from uuid import uuid4

import psycopg2
from psycopg2 import sql


SPEC = importlib.util.spec_from_file_location(
    "model_run_plan_runtime", Path(__file__).resolve().parents[1] / "services/dts-dbt/run-with-plan.py"
)
runtime = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(runtime)


class InitializationBoundaryTest(unittest.TestCase):
    def test_approved_initialization_with_date_filter_is_rejected_before_opening_profile(self):
        date_range = {"field": "event_date", "fromInclusive": "2026-11-01", "toExclusive": "2026-12-01"}
        group, identifier = str(uuid4()), str(uuid4())
        checksum = "a" * 64
        args = ["lease", "project", group, identifier, checksum, "INITIALIZE", "dev", "--", "dbt"]
        for output_range, sources in ((date_range, []), (None, [{"range": date_range}])):
            with self.subTest(output_range=output_range, sources=sources):
                plan = {
                    "id": identifier, "checksum": checksum,
                    "expiresAt": (datetime.now(timezone.utc) + timedelta(minutes=1)).isoformat(),
                    "request": {"mode": "INITIALIZE", "outputRange": output_range, "sources": sources},
                }
                document = {"schemaVersion": 1, "tenantId": "test", "pipelineRunGroupId": group, "plan": plan}
                with patch.object(runtime, "verify_project"), patch.object(runtime, "read_json", return_value=document), \
                        patch.object(runtime, "profile") as profile:
                    with self.assertRaises(runtime.PlanFailure) as rejected:
                        runtime.execute(args)
                    self.assertEqual(rejected.exception.code, "MODEL_RUN_PLAN_INVALID")
                    profile.assert_not_called()


    def test_selected_batch_snapshot_rejects_invalid_mode_type_or_missing_inputs(self):
        group, identifier = str(uuid4()), str(uuid4())
        checksum = "a" * 64
        for mode, flag, sources in (("INCREMENTAL", True, [{}]), ("INITIALIZE", "true", [{}]),
                                   ("INITIALIZE", None, [{}]), ("INITIALIZE", True, [])):
            with self.subTest(mode=mode, flag=flag, sources=sources):
                plan = {
                    "id": identifier, "checksum": checksum,
                    "expiresAt": (datetime.now(timezone.utc) + timedelta(minutes=1)).isoformat(),
                    "inputs": [{}],
                    "request": {"mode": mode, "initializeFromSelectedBatches": flag, "sources": sources},
                }
                document = {"schemaVersion": 1, "tenantId": "test", "pipelineRunGroupId": group, "plan": plan}
                args = ["lease", "project", group, identifier, checksum, mode, "dev", "--", "dbt"]
                with (patch.object(runtime, "verify_project"), patch.object(runtime, "read_json", return_value=document),
                      patch.object(runtime, "profile") as profile):
                    with self.assertRaises(runtime.PlanFailure) as rejected:
                        runtime.execute(args)
                    self.assertEqual(rejected.exception.code, "MODEL_RUN_PLAN_INVALID")
                    profile.assert_not_called()


class SourceIdentityTest(unittest.TestCase):
    def test_unknown_identity_does_not_become_a_verified_object(self):
        cursor = Mock()
        runtime.verify_source_identity(cursor, {"objectId": None})
        cursor.execute.assert_not_called()

    def test_known_identity_must_match_after_the_relation_is_locked(self):
        cursor = Mock()
        cursor.fetchone.return_value = (42,)
        fact = {"objectId": 42, "schemaName": "ods", "tableName": "payments"}
        runtime.verify_source_identity(cursor, fact)
        cursor.fetchone.return_value = (43,)
        with self.assertRaises(runtime.PlanFailure) as rejected:
            runtime.verify_source_identity(cursor, fact)
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INPUT_OBJECT_CHANGED")

    def test_invalid_physical_identity_cannot_execute_sql(self):
        for value in (True, 0, -1, "42", 4294967296):
            with self.subTest(value=value):
                cursor = Mock()
                with self.assertRaises(runtime.PlanFailure):
                    runtime.verify_source_identity(cursor, {"objectId": value})
                cursor.execute.assert_not_called()


@unittest.skipUnless(os.environ.get("DTS_F3_PG_DSN"), "DTS_F3_PG_DSN is required for isolated PostgreSQL tests")
class InputSnapshotPostgresTest(unittest.TestCase):
    def setUp(self):
        self.dsn = os.environ["DTS_F3_PG_DSN"]
        self.connection = psycopg2.connect(self.dsn)
        self.addCleanup(self.connection.close)
        self.connection.autocommit = True
        params = self.connection.get_dsn_parameters()
        self.assertTrue(params["dbname"].startswith("f3_"), "Only a dedicated f3_ test database is allowed")
        self.source_schema = "f3_runtime_" + uuid4().hex
        self.snapshot_schema = "__dts_plan_" + uuid4().hex
        self.config = {
            "host": params["host"], "port": params["port"], "dbname": params["dbname"],
            "user": params["user"], "password": os.environ.get("DTS_F3_PG_PASSWORD", ""),
            "application_name": "dts_model_" + uuid4().hex,
        }
        self.addCleanup(self.drop_owned_schemas)
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("create schema {}").format(sql.Identifier(self.source_schema)))
            cursor.execute(sql.SQL("create table {}.payments (_dts_task_id bigint, _dts_batch_id text, amount integer)")
                           .format(sql.Identifier(self.source_schema)))
            cursor.execute(sql.SQL("insert into {}.payments values (7,'batch-a',10),(7,'batch-a',20),(7,'batch-b',999),(8,'batch-a',888)")
                           .format(sql.Identifier(self.source_schema)))
            cursor.execute("select c.oid::bigint from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname=%s and c.relname='payments'", (self.source_schema,))
            oid = cursor.fetchone()[0]
        self.fact = {
            "sourceBindingId": str(uuid4()), "taskId": 7, "batchId": "batch-a", "committedRows": 2,
            "schemaName": self.source_schema, "tableName": "payments", "objectId": oid,
        }
        self.plan = {"inputs": [self.fact], "upstreams": [], "request": {
            "mode": "INCREMENTAL", "budget": {"maxInputRows": 10, "timeoutSeconds": 10}}}

    def drop_owned_schemas(self):
        with self.connection.cursor() as cursor:
            for schema in (self.source_schema, self.snapshot_schema):
                cursor.execute(sql.SQL("drop schema if exists {} cascade").format(sql.Identifier(schema)))

    def assert_snapshot_absent(self):
        with self.connection.cursor() as cursor:
            cursor.execute("select exists(select 1 from pg_namespace where nspname=%s)", (self.snapshot_schema,))
            self.assertFalse(cursor.fetchone()[0])

    def test_snapshot_copies_only_the_pinned_task_and_batch(self):
        result = runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(result, {"inputRows": 2, "sourceRows": {self.fact["sourceBindingId"]: 2}, "upstreamRows": {}})
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("select amount from {}.{} order by amount").format(
                sql.Identifier(self.snapshot_schema), sql.Identifier("input_" + self.fact["sourceBindingId"].replace("-", ""))))
            self.assertEqual(cursor.fetchall(), [(10,), (20,)])

    def test_initialization_rejects_another_batch_task_or_untagged_row(self):
        self.plan["request"]["mode"] = "INITIALIZE"
        relation = sql.Identifier(self.source_schema, "payments")
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("delete from {} where amount in (999,888)").format(relation))
            for task, batch in ((7, "batch-b"), (8, "batch-a"), (None, "batch-a"), (7, None)):
                with self.subTest(task=task, batch=batch):
                    cursor.execute(sql.SQL("insert into {} values (%s,%s,30)").format(relation), (task, batch))
                    try:
                        with self.assertRaises(runtime.PlanFailure) as rejected:
                            runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
                        self.assertEqual(rejected.exception.code, "MODEL_RUN_INITIALIZE_INPUT_INCOMPLETE")
                        self.assert_snapshot_absent()
                    finally:
                        cursor.execute(sql.SQL("delete from {} where amount=30").format(relation))

    def test_initialization_accepts_a_batch_covering_the_whole_relation(self):
        self.plan["request"]["mode"] = "INITIALIZE"
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("delete from {}.payments where amount in (999,888)").format(sql.Identifier(self.source_schema)))
        self.assertEqual(runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")["inputRows"], 2)

    def test_selected_batch_initialization_uses_only_pinned_rows_and_keeps_history(self):
        self.plan["request"].update(mode="INITIALIZE", initializeFromSelectedBatches=True)
        result = runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(result["sourceRows"], {self.fact["sourceBindingId"]: 2})
        selected = "input_" + self.fact["sourceBindingId"].replace("-", "")
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("select sum(amount) from {}").format(sql.Identifier(self.snapshot_schema, selected)))
            self.assertEqual(cursor.fetchone()[0], 30)
            cursor.execute(sql.SQL("select array_agg(amount order by amount) from {}.payments")
                           .format(sql.Identifier(self.source_schema)))
            self.assertEqual(cursor.fetchone()[0], [10, 20, 888, 999])

    def test_selected_batch_initialization_still_rejects_changed_batch_rows(self):
        self.plan["request"].update(mode="INITIALIZE", initializeFromSelectedBatches=True)
        self.fact["committedRows"] = 3
        with self.assertRaises(runtime.PlanFailure) as rejected:
            runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INPUT_BATCH_CHANGED")
        self.assert_snapshot_absent()

    def test_initialization_accepts_verified_table_snapshot_with_multiple_writers(self):
        import hashlib

        self.plan["request"]["mode"] = "INITIALIZE"
        with self.connection.cursor() as cursor:
            cursor.execute("""select c.oid::bigint, md5(jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,
                a.attidentity,a.attgenerated,pg_get_expr(d.adbin,d.adrelid)) order by a.attnum)::text)
                from pg_class c join pg_namespace n on n.oid=c.relnamespace join pg_attribute a on a.attrelid=c.oid
                left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                where n.nspname=%s and c.relname='payments' and a.attnum>0 and not a.attisdropped group by c.oid""",
                (self.source_schema,))
            oid, digest = cursor.fetchone()
            cursor.execute(sql.SQL("select coalesce(_dts_task_id::text,''), coalesce(_dts_batch_id::text,''), count(*) from {}.payments group by 1, 2").format(
                sql.Identifier(self.source_schema)))
            groups = sorted(cursor.fetchall(), key=lambda row: (row[0], row[1]))
        total = sum(row[2] for row in groups)
        parts = [f"{oid}:{digest}:{total}"] + [f"{t}\0{b}\0{c}" for t, b, c in groups]
        snapshot_id = "table-snapshot:v1:" + hashlib.sha256("\n".join(parts).encode("utf-8")).hexdigest()[:32]
        self.fact.update(inputScope="TABLE_SNAPSHOT", taskId=0, executionId=0, batchId=snapshot_id,
                         committedRows=total, objectId=oid, columnDigest=digest)
        result = runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(result["inputRows"], 4)
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("select amount from {}.{} order by amount").format(
                sql.Identifier(self.snapshot_schema), sql.Identifier("input_" + self.fact["sourceBindingId"].replace("-", ""))))
            self.assertEqual(cursor.fetchall(), [(10,), (20,), (888,), (999,)])
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("update {}.payments set _dts_batch_id='batch-z' where amount=888").format(
                sql.Identifier(self.source_schema)))
        self.drop_owned_schemas()
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("create schema {}").format(sql.Identifier(self.source_schema)))
            cursor.execute(sql.SQL("create table {}.payments (_dts_task_id bigint, _dts_batch_id text, amount integer)")
                           .format(sql.Identifier(self.source_schema)))
            cursor.execute(sql.SQL("insert into {}.payments values (7,'batch-a',10),(7,'batch-a',20),(7,'batch-b',999),(8,'batch-z',888)")
                           .format(sql.Identifier(self.source_schema)))
        with self.assertRaises(runtime.PlanFailure) as rejected:
            runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INPUT_OBJECT_CHANGED")

    def test_direct_input_without_oid_is_locked_before_upstream_verification(self):
        self.fact["objectId"] = None

        def check_lock(cursor, plan, tenant):
            with self.connection.cursor() as writer:
                writer.execute("set lock_timeout='100ms'")
                with self.assertRaises(psycopg2.errors.LockNotAvailable):
                    writer.execute(sql.SQL("alter table {}.payments add column test_lock text").format(sql.Identifier(self.source_schema)))

        with patch.object(runtime, "verify_upstream_receipts", side_effect=check_lock) as verified:
            self.assertEqual(runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")["inputRows"], 2)
        verified.assert_called_once()

    def test_incomplete_initialization_stops_before_writing_receipts_or_running_dbt(self):
        group, identifier, source_id = str(uuid4()), str(uuid4()), str(uuid4())
        checksum = "a" * 64
        self.fact["dataSourceId"] = source_id
        self.plan.update(id=identifier, checksum=checksum, expiresAt=(datetime.now(timezone.utc) + timedelta(minutes=1)).isoformat(),
                         target={"database": self.config["dbname"], "schema": "public", "dataSourceId": source_id})
        self.plan["request"].update(mode="INITIALIZE", sources=[{}])
        document = {"schemaVersion": 1, "tenantId": "tenant-a", "pipelineRunGroupId": group, "plan": self.plan}
        args = ["lease", "project", group, identifier, checksum, "INITIALIZE", "dev", "--", "dbt"]
        with (
            patch.object(runtime, "verify_project"),
            patch.object(runtime, "read_json", return_value=document),
            patch.object(runtime, "profile", return_value=self.config),
            patch.object(runtime.signal, "signal"),
            patch.object(runtime, "prepare_data_receipts") as receipts_table,
            patch.object(runtime, "write_input_receipt") as input_receipt,
            patch.object(runtime.subprocess, "run") as run_dbt,
        ):
            with self.assertRaises(runtime.PlanFailure) as rejected:
                runtime.execute(args)
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INITIALIZE_INPUT_INCOMPLETE")
        receipts_table.assert_not_called()
        input_receipt.assert_not_called()
        run_dbt.assert_not_called()

    def test_confirmed_history_is_a_whole_relation_and_rechecks_physical_identity(self):
        model = str(uuid4())
        with self.connection.cursor() as cursor:
            cursor.execute("""select c.oid::bigint, md5(jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,
                a.attidentity,a.attgenerated,pg_get_expr(d.adbin,d.adrelid)) order by a.attnum)::text)
                from pg_class c join pg_namespace n on n.oid=c.relnamespace join pg_attribute a on a.attrelid=c.oid
                left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                where n.nspname=%s and c.relname='payments' and a.attnum>0 and not a.attisdropped group by c.oid""",
                (self.source_schema,))
            oid, digest = cursor.fetchone()
            cursor.execute(sql.SQL("select count(*) from {}.payments").format(sql.Identifier(self.source_schema)))
            count = cursor.fetchone()[0]
        upstream = {"pin":{"modelSpecId":model}, "schemaName":self.source_schema, "identifier":"payments",
                    "databaseName":self.config["dbname"], "confirmedTable":{"objectId":oid,"columnDigest":digest}}
        plan = dict(self.plan, inputs=[], upstreams=[upstream])
        result = runtime.prepare_inputs(self.config,plan,self.snapshot_schema,"tenant-a")
        self.assertEqual(result["upstreamRows"][model],count)
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("alter table {}.payments add column new_field text").format(sql.Identifier(self.source_schema)))
            with self.assertRaises(runtime.PlanFailure) as rejected:
                runtime.verify_upstream_receipts(cursor,plan,"tenant-a")
        self.assertEqual(rejected.exception.code,"MODEL_RUN_UPSTREAM_DATA_CHANGED")

    def test_same_name_replacement_with_equal_row_count_is_rejected(self):
        with self.connection.cursor() as cursor:
            cursor.execute(sql.SQL("drop table {}.payments").format(sql.Identifier(self.source_schema)))
            cursor.execute(sql.SQL("create table {}.payments (_dts_task_id bigint, _dts_batch_id text, amount integer)")
                           .format(sql.Identifier(self.source_schema)))
            cursor.execute(sql.SQL("insert into {}.payments values (7,'batch-a',10),(7,'batch-a',20)")
                           .format(sql.Identifier(self.source_schema)))
        with self.assertRaises(runtime.PlanFailure) as rejected:
            runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INPUT_OBJECT_CHANGED")
        self.assert_snapshot_absent()

    def test_changed_batch_rolls_back_the_snapshot_instead_of_accepting_partial_input(self):
        self.fact["committedRows"] = 3
        with self.assertRaises(runtime.PlanFailure) as rejected:
            runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INPUT_BATCH_CHANGED")
        self.assert_snapshot_absent()

    def test_declared_input_budget_is_enforced_before_snapshot_commit(self):
        self.plan["request"]["budget"]["maxInputRows"] = 1
        with self.assertRaises(runtime.PlanFailure) as rejected:
            runtime.prepare_inputs(self.config, self.plan, self.snapshot_schema, "tenant-a")
        self.assertEqual(rejected.exception.code, "MODEL_RUN_INPUT_BUDGET_EXCEEDED")
        self.assert_snapshot_absent()

    def test_trial_count_check_uses_a_read_only_transaction(self):
        with psycopg2.connect(self.dsn) as connection:
            connection.set_session(readonly=True, autocommit=False)
            with connection.cursor() as cursor:
                runtime.lock_upstreams(cursor, self.plan)
            self.assertEqual(runtime.verify_counts(connection, [self.fact], 10), 2)
        self.assert_snapshot_absent()


if __name__ == "__main__":
    unittest.main()
