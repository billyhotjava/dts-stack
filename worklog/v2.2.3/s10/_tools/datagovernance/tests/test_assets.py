"""Failure scenarios for the integration consistency gate."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import json
import shutil
import tempfile
import unittest
from pathlib import Path

import manage


class IntegrationAssetsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "it"
        shutil.copytree(manage.IT, self.root, ignore=shutil.ignore_patterns("__pycache__"))
        shutil.copytree(TOOLS, self.root.parent / "_tools/datagovernance", ignore=shutil.ignore_patterns("__pycache__"))

    def reseal(self, relative):
        manifest_path = self.root / '../_tools/datagovernance/legacy-inputs/catalog/manifest.json'
        manifest = json.loads(manifest_path.read_text())
        for asset in manifest["assets"]:
            if asset["path"] == relative:
                asset["sha256"] = manage.sha((self.root / relative).read_bytes())
        manifest_path.write_bytes(manage.encoded(manifest))

    def test_complete_snapshot_works_without_original_directories(self):
        result = manage.check(self.root)
        self.assertEqual(sum(result["fixtureRows"].values()), 420)
        self.assertEqual(result["modelCounts"], {"pjmIncludingEqp": 77, "finance": 21, "patent": 1})
        self.assertEqual(len(result["screens"]), 15)

    def test_file_drift_blocks_check(self):
        path = self.root / "02-ingestion/pjm/ods_budget_v2.csv"
        path.write_bytes(path.read_bytes() + b"changed")
        with self.assertRaisesRegex(AssertionError, "asset drift"):
            manage.check(self.root)

    def test_csv_excel_disagreement_blocks_even_with_new_file_hash(self):
        relative = "02-ingestion/finance/ods_finance_aux_balance_personal.csv"
        path = self.root / relative
        path.write_text(path.read_text(encoding="utf-8-sig").replace("12500", "99999", 1), encoding="utf-8-sig")
        self.reseal(relative)
        with self.assertRaisesRegex(AssertionError, "CSV/XLSX mismatch"):
            manage.check(self.root)

    def test_environment_bound_screen_blocks_even_with_new_file_hash(self):
        relative = "05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"
        path = self.root / relative
        path.write_text(path.read_text().replace("{{DATABASE_ID}}", "1"))
        self.reseal(relative)
        with self.assertRaisesRegex(AssertionError, "environment-bound database"):
            manage.check(self.root)

    def test_unsupported_screen_version_blocks(self):
        relative = "05-applications/pjm/current/gpmc-budget-board-v4.json"
        path = self.root / relative
        spec = json.loads(path.read_text())
        spec["schemaVersion"] = 3
        path.write_bytes(manage.encoded(spec))
        self.reseal(relative)
        with self.assertRaisesRegex(AssertionError, "unsupported schema"):
            manage.check(self.root)

    def test_stale_manifest_blocks_even_with_new_file_hash(self):
        relative = "../_tools/datagovernance/legacy-inputs/pjm/models/dbt_model/target/manifest.json"
        path = self.root / relative
        manifest = json.loads(path.read_text())
        key = next(k for k in manifest["nodes"] if k.endswith(".biz_dws_eqp_task_rollup"))
        del manifest["nodes"][key]
        path.write_bytes(manage.encoded(manifest))
        self.reseal(relative)
        with self.assertRaisesRegex(AssertionError, "ZIP extraction drift"):
            manage.check(self.root)

    def test_unknown_screen_table_blocks(self):
        relative = "05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"
        path = self.root / relative
        path.write_text(path.read_text().replace("public.biz_ads_eqp_tracking_board", "public.biz_missing_table"))
        self.reseal(relative)
        with self.assertRaisesRegex(AssertionError, "unknown screen tables"):
            manage.check(self.root)


if __name__ == "__main__":
    unittest.main()
