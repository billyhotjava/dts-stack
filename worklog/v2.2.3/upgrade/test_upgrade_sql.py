#!/usr/bin/env python3
"""Opt-in SQL integration checks in session TEMP tables; no persistent business writes."""
import json
import os
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parent
CONTAINER = os.environ.get("DTS_UPGRADE_PG_TEST_CONTAINER")
BASE_SCREEN_TABLES = """
CREATE TEMP TABLE analytics_screen (
    id bigint, name text, description text, width int, height int,
    background_color text, background_image text, components_json text,
    archived boolean, creator_id bigint);
CREATE TEMP TABLE analytics_screen_version (
    id bigint, screen_id bigint, version_no int, status text, current_published boolean,
    name text, description text, width int, height int, background_color text,
    background_image text, components_json text, creator_id bigint);
CREATE TEMP TABLE analytics_screen_access (
    id bigint, screen_id bigint, grantee_type text, grantee_id text, permission text);
INSERT INTO analytics_screen VALUES (1, 'fixture', null, 1920, 1080, '#000', null,
    '[{"sql":"private fixture SQL"}]', false, 7);
INSERT INTO analytics_screen_version VALUES (2, 1, 1, 'PUBLISHED', true, 'fixture',
    null, 1920, 1080, '#000', null, '[{"sql":"private fixture SQL"}]', 7);
INSERT INTO analytics_screen_access VALUES (3, 1, 'USER', '7', 'OWNER');
"""


@unittest.skipUnless(CONTAINER, "set DTS_UPGRADE_PG_TEST_CONTAINER for an authorized PostgreSQL test instance")
class UpgradeSqlTests(unittest.TestCase):
    def execute(self, filename, fixture=""):
        # The tested script is unchanged except public -> pg_temp qualification.
        # Fixtures are session-local TEMP objects created before its READ ONLY transaction.
        script = (ROOT / filename).read_text(encoding="utf-8").replace("public.", "pg_temp.")
        command = ["docker", "exec", "-i", CONTAINER, "sh", "-c",
                   'exec psql -X -q -A -t -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres']
        return subprocess.run(command, input="\\set ON_ERROR_STOP on\n" + fixture + "\n" + script,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              universal_newlines=True, timeout=90)

    def assert_preflight(self, fixture, blocked):
        result = self.execute("preflight.sql", fixture)
        if blocked:
            self.assertNotEqual(result.returncode, 0, result.stdout)
            self.assertIn("UPGRADE_PREFLIGHT_REVIEW_REQUIRED", result.stderr)
        else:
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("READONLY_PREFLIGHT_COMPLETE", result.stderr)

    def test_absent_legacy_tables_are_supported(self):
        self.assert_preflight("", False)

    def test_model_spec_v1_and_v2_legacy_column_residue_are_blocked(self):
        for row in ["(1, null)", "(2, 7)"]:
            with self.subTest(row=row):
                self.assert_preflight("CREATE TEMP TABLE modeling_model_spec "
                    "(contract_version int, object_id bigint); INSERT INTO modeling_model_spec VALUES "
                    + row + ";", True)

    def test_revision_v2_legacy_payload_is_blocked(self):
        self.assert_preflight("CREATE TEMP TABLE modeling_model_spec_revision "
            "(contract_version int, spec_json text); "
            "INSERT INTO modeling_model_spec_revision VALUES (2, '{}');", True)

    def test_clean_v2_spec_and_revision_are_supported(self):
        self.assert_preflight("CREATE TEMP TABLE modeling_model_spec "
            "(contract_version int, object_id bigint); INSERT INTO modeling_model_spec VALUES (2, null);"
            "CREATE TEMP TABLE modeling_model_spec_revision (contract_version int, spec_json text);"
            "INSERT INTO modeling_model_spec_revision VALUES (2, null);", False)

    def test_legacy_ledger_and_catalog_identity_are_blocked(self):
        for fixture in [
            "CREATE TEMP TABLE modeling_plan_version (id int); INSERT INTO modeling_plan_version VALUES (1);",
            "CREATE TEMP TABLE modeling_dimension_definition_legacy_map (id int); "
            "INSERT INTO modeling_dimension_definition_legacy_map VALUES (1);",
            "CREATE TEMP TABLE asset_grant (asset_type text); INSERT INTO asset_grant VALUES ('MODELING_PLAN');"]:
            with self.subTest(fixture=fixture):
                self.assert_preflight(fixture, True)

    def test_canonical_asset_type_is_preserved(self):
        self.assert_preflight("CREATE TEMP TABLE asset_grant (asset_type text); "
            "INSERT INTO asset_grant VALUES ('CARD');", False)

    def test_ingestion_selector_content_and_schema_dependency_are_blocked(self):
        base = "CREATE TEMP TABLE ingestion_task (dbt_model_selector text, dbt_dag_selector text);"
        for suffix in [
            "INSERT INTO ingestion_task VALUES ('model', null);",
            "CREATE INDEX fixture_selector ON ingestion_task(dbt_model_selector);",
            "CREATE TEMP VIEW fixture_selector AS SELECT dbt_model_selector FROM ingestion_task;",
            "ALTER TABLE ingestion_task ADD CHECK (dbt_model_selector IS NULL);"]:
            with self.subTest(suffix=suffix):
                self.assert_preflight(base + suffix, True)
        self.assert_preflight(base + "INSERT INTO ingestion_task VALUES ('  ', null);", False)

    def test_unclassified_screen_requires_review(self):
        self.assert_preflight("CREATE TEMP TABLE analytics_screen (classification text); "
            "INSERT INTO analytics_screen VALUES ('');", True)

    def test_screen_inventory_supports_legacy_columns_and_hides_raw_sql(self):
        result = self.execute("screen-inventory.sql", BASE_SCREEN_TABLES)
        self.assertEqual(result.returncode, 0, result.stderr)
        document = json.loads(result.stdout)
        self.assertEqual(document["kind"], "dts-screen-inventory")
        self.assertEqual(len(document["screens"]), 1)
        self.assertEqual(document["versions"][0]["current_published"], True)
        self.assertEqual(document["access"][0]["level_override"], False)
        self.assertNotIn("private fixture SQL", result.stdout)
        self.assertEqual(len(document["screens"][0]["content_md5"]), 32)

    def test_new_nullable_screen_columns_do_not_change_legacy_fingerprint(self):
        before = self.execute("screen-inventory.sql", BASE_SCREEN_TABLES)
        after = self.execute("screen-inventory.sql", BASE_SCREEN_TABLES + """
ALTER TABLE analytics_screen ADD theme text;
ALTER TABLE analytics_screen ADD variables_json text;
ALTER TABLE analytics_screen ADD pages_json text;
ALTER TABLE analytics_screen ADD carousel_json text;
ALTER TABLE analytics_screen ADD v2_spec_json text;
ALTER TABLE analytics_screen_access ADD level_override boolean DEFAULT false;
""")
        self.assertEqual(before.returncode, 0, before.stderr)
        self.assertEqual(after.returncode, 0, after.stderr)
        first, second = json.loads(before.stdout), json.loads(after.stdout)
        for section in ["screens", "versions", "access"]:
            self.assertEqual(first[section], second[section])

    def test_screen_inventory_fails_if_required_relation_is_missing(self):
        result = self.execute("screen-inventory.sql")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("does not exist", result.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
