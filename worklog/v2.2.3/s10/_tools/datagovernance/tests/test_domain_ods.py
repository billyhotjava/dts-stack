"""Failure checks for warehouse-planning references and ODS structure contracts."""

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

import domain_layout
import manage
import ods_package


class DomainOdsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name) / "it"
        shutil.copytree(manage.IT, self.root, ignore=shutil.ignore_patterns("__pycache__"))
        shutil.copytree(TOOLS, self.root.parent / "_tools/datagovernance", ignore=shutil.ignore_patterns("__pycache__"))

    def reseal(self, path):
        manifest_path = self.root / '../_tools/datagovernance/legacy-inputs/catalog/ods-manifest.json'
        payload = json.loads(manifest_path.read_text())
        for item in payload["files"]:
            if item["path"] == str(path.relative_to(self.root)):
                item["sha256"] = ods_package.digest(path.read_bytes())
        manifest_path.write_text(json.dumps(payload))

    def test_missing_business_process_blocks_planning(self):
        path = self.root / "01-planning/business-processes.json"
        payload = json.loads(path.read_text())
        payload["items"] = [row for row in payload["items"] if row["code"] != "PRJ_BUDGET"]
        path.write_text(json.dumps(payload))
        with self.assertRaisesRegex(AssertionError, "model process/domain mismatch"):
            domain_layout.verify(self.root)

    def test_duplicate_shared_finance_domain_blocks_planning(self):
        path = self.root / "01-planning/business-categories-and-domains.json"
        payload = json.loads(path.read_text())
        payload["dataDomains"].append(next(row for row in payload["dataDomains"] if row["code"] == "FINANCE"))
        path.write_text(json.dumps(payload))
        with self.assertRaisesRegex(AssertionError, "duplicate data domain"):
            domain_layout.verify(self.root)

    def test_missing_identity_blocks_even_after_resealing_file_hash(self):
        path = self.root / "../_tools/datagovernance/legacy-inputs/finance/models/ods/dbt_model/ods-tables.json"
        payload = json.loads(path.read_text())
        payload["tables"][0]["columns"][0]["identity"] = False
        path.write_text(json.dumps(payload))
        self.reseal(path)
        with self.assertRaises(AssertionError):
            ods_package.verify(self.root)

    def test_different_macro_blocks_even_after_resealing_file_hash(self):
        path = self.root / "../_tools/datagovernance/legacy-inputs/pjm/models/ods/dbt_model/macros/dts_schema_only.sql"
        path.write_text(path.read_text() + "\n-- unreviewed change\n")
        self.reseal(path)
        with self.assertRaises(AssertionError):
            ods_package.verify(self.root)


if __name__ == "__main__":
    unittest.main()
