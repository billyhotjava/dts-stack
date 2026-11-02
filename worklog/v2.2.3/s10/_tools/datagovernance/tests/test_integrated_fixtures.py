"""Business QA must read actual fixtures rather than legacy field-mapping CSVs."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import importlib.util
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

import psycopg2
import business_assertions

ROOT = ASSETS
REAL_PATH = type(ROOT)
spec = importlib.util.spec_from_file_location("fixture_builder", ROOT / "../_tools/datagovernance/generators/pjm/build_integrated_package.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class IntegratedFixtureTest(unittest.TestCase):
    def test_business_oracle_reads_only_the_selected_business_fixtures(self):
        with tempfile.TemporaryDirectory() as temporary:
            qa = Path(temporary)
            (qa / "fixture-load.json").write_text("{}")
            observed = []

            def mapped_path(value):
                value = str(value)
                for source, target in [("/fixtures", ROOT), ("/asset-tools", TOOLS), ("/qa", qa)]:
                    if value == source or value.startswith(source + "/"):
                        return target / value[len(source):].lstrip("/")
                return REAL_PATH(value)

            def verify(connection, root, package, schema):
                tables = ["ods_eqp_project_info", "ods_eqp_node_plan_import", "ods_eqp_payment_plan", "ods_eqp_risk"] if package == "eqp" else ["ods_budget_v2"]
                for table in tables:
                    self.assertTrue(business_assertions.read_rows(root, table), table)
                observed.append(package)
                return {"status": "PASS"}

            def execute_program(*args, **kwargs):
                with patch("pathlib.Path", side_effect=mapped_path), patch.object(psycopg2, "connect", return_value=Mock()), \
                        patch.object(business_assertions, "verify_business", side_effect=verify), patch.object(sys, "path", sys.path.copy()):
                    exec(kwargs["input"], {})

            with patch.object(builder, "run", side_effect=execute_program):
                for scope in ["pjm", "eqp"]:
                    with self.subTest(scope=scope):
                        builder.fixture_qa("isolated-test", qa, qa, scope, verify=True)
                        self.assertTrue(json.loads((qa / "business-checks.json").read_text())["odsRowsPreserved"])
            self.assertEqual(observed, ["pjm-separated", "eqp"])
