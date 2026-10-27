#!/usr/bin/env bash
set -euo pipefail
REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
python3 - "${REPO_ROOT}" <<'PY_TEST'
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import tempfile
import unittest

REPO = Path(sys.argv[1])
INVOCATION = "53277802-4eda-4fd2-b246-10e8526779d7"


class DbtIngestionTest(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory(prefix="dts-om-test-")
        self.addCleanup(self.work.cleanup)
        self.root = Path(self.work.name)
        self.artifacts = self.root / 'scoped run "one"' / "target"
        self.artifacts.mkdir(parents=True)
        self.manifest = {
            "metadata": {"invocation_id": INVOCATION},
            "nodes": {"test.dts.check_one": {"database": "biadmin", "resource_type": "test"}},
        }
        self.results = {
            "metadata": {"invocation_id": INVOCATION},
            "results": [{"unique_id": "test.dts.check_one", "status": "pass"}],
        }
        self.write_artifacts()
        self.config = self.root / "dbt.yml"
        self.config.write_text((REPO / "services/dts-openmetadata/ingestion/dbt.yml").read_text())
        source = (REPO / "services/dts-openmetadata/ingestion/run-dbt-ingestion.sh").read_text()
        # Substitute only container filesystem locations in this isolated host harness.
        source = source.replace("/opt/openmetadata/ingestion/dbt.yml", str(self.config))
        source = source.replace("/tmp/openmetadata-dbt.yml", str(self.root / "legacy-config.yml"))
        self.script = self.root / "ingestion.sh"
        self.script.write_text(source)
        tools = self.root / "tools"
        tools.mkdir()
        metadata = tools / "metadata"
        metadata.write_text("""#!/usr/bin/env python3
import json, os, stat, sys
from pathlib import Path
config = Path(sys.argv[sys.argv.index('-c') + 1])
Path(os.environ['CAPTURE']).write_text(json.dumps({
    'text': config.read_text(), 'mode': stat.S_IMODE(config.stat().st_mode),
    'path': str(config), 'args': sys.argv[1:],
}))
raise SystemExit(int(os.environ.get('METADATA_EXIT', '0')))
""")
        metadata.chmod(0o755)
        self.capture = self.root / "capture.json"
        self.env = dict(os.environ)
        for key in list(self.env):
            if key.startswith(("DBT_", "OPENMETADATA_")):
                del self.env[key]
        self.env.update(
            PATH=str(tools) + os.pathsep + os.environ["PATH"],
            TMPDIR=str(self.root),
            CAPTURE=str(self.capture),
            DBT_MANIFEST_PATH=str(self.artifacts / "manifest.json"),
            DBT_RUN_RESULTS_PATH=str(self.artifacts / "run_results.json"),
            DBT_CATALOG_PATH=str(self.artifacts / "catalog.json"),
            OPENMETADATA_AUTH_TOKEN="fixture-secret-token",
            OPENMETADATA_ALLOW_NO_AUTH="false",
            OPENMETADATA_HOST_PORT="http://metadata.invalid/api",
            OPENMETADATA_DBT_SERVICE="warehouse",
        )

    def write_artifacts(self):
        (self.artifacts / "manifest.json").write_text(json.dumps(self.manifest))
        (self.artifacts / "run_results.json").write_text(json.dumps(self.results))

    def run_ingestion(self):
        return subprocess.run(
            ["sh", str(self.script)], env=self.env,
            stdout=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True,
        )

    def captured(self):
        return json.loads(self.capture.read_text())

    def scalar(self, name):
        match = re.search(r"^\s*" + name + r":\s*(.+)$", self.captured()["text"], re.MULTILINE)
        self.assertIsNotNone(match, name)
        value = match.group(1)
        return json.loads(value) if value.startswith('"') or value == "null" else value

    def test_scoped_directory_reaches_metadata(self):
        for key in ["DBT_MANIFEST_PATH", "DBT_RUN_RESULTS_PATH", "DBT_CATALOG_PATH"]:
            self.env.pop(key)
        self.env["DBT_ARTIFACT_DIR"] = str(self.artifacts)
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.capture.exists(), result.stderr)
        self.assertEqual(self.scalar("dbtManifestFilePath"), str(self.artifacts / "manifest.json"))
        self.assertEqual(self.scalar("dbtRunResultsFilePath"), str(self.artifacts / "run_results.json"))

    def test_individual_paths_are_used_by_connector(self):
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.scalar("dbtManifestFilePath"), self.env["DBT_MANIFEST_PATH"])
        self.assertEqual(self.scalar("dbtRunResultsFilePath"), self.env["DBT_RUN_RESULTS_PATH"])

    def test_missing_optional_catalog_is_null(self):
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIsNone(self.scalar("dbtCatalogFilePath"))

    def test_existing_catalog_is_used(self):
        (self.artifacts / "catalog.json").write_text('{"nodes": {}}')
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.scalar("dbtCatalogFilePath"), self.env["DBT_CATALOG_PATH"])

    def test_malformed_run_results_is_rejected_before_metadata(self):
        (self.artifacts / "run_results.json").write_text("{broken")
        result = self.run_ingestion()
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(self.capture.exists())

    def test_mismatched_invocations_are_rejected_before_metadata(self):
        self.results["metadata"]["invocation_id"] = "another-run"
        self.write_artifacts()
        result = self.run_ingestion()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("dbt_invocation_mismatch", result.stderr)
        self.assertFalse(self.capture.exists())

    def test_failed_quality_result_can_be_ingested(self):
        self.results["results"][0]["status"] = "fail"
        self.write_artifacts()
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.capture.exists())

    def test_missing_artifacts_remain_optional(self):
        (self.artifacts / "manifest.json").unlink()
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0)
        self.assertIn("status=skipped reason=dbt_artifacts_not_found", result.stderr)
        self.assertFalse(self.capture.exists())

    def test_missing_token_is_rejected(self):
        self.env["OPENMETADATA_AUTH_TOKEN"] = ""
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 2)
        self.assertFalse(self.capture.exists())

    def test_forbidden_database_remains_blocked(self):
        self.manifest["nodes"]["test.dts.check_one"]["database"] = "dts_platform"
        self.write_artifacts()
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 2)
        self.assertIn("forbidden", result.stderr)
        self.assertFalse(self.capture.exists())

    def test_secret_config_is_private_and_removed(self):
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 0, result.stderr)
        captured = self.captured()
        self.assertEqual(captured["mode"], 0o600)
        self.assertFalse(Path(captured["path"]).exists())
        self.assertNotIn("fixture-secret-token", result.stdout + result.stderr)

    def test_connector_failure_is_preserved_and_secret_removed(self):
        self.env["METADATA_EXIT"] = "7"
        result = self.run_ingestion()
        self.assertEqual(result.returncode, 7)
        self.assertFalse(Path(self.captured()["path"]).exists())


unittest.main(argv=[sys.argv[0]], verbosity=2)
PY_TEST
