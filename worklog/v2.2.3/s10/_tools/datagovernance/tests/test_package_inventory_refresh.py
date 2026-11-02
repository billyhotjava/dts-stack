"""Regress stale PJM inventory copied into the independent EQP/PJM ZIPs."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import json
import unittest
import zipfile
from pathlib import Path

import yaml
from refresh_integrated_inventory import refresh_contract

ROOT = ASSETS
class PackageInventoryRefreshTest(unittest.TestCase):
    def test_each_domain_counts_only_its_canonical_business_models(self):
        for domain, expected in {
            "eqp": (14, 3, 2, 3, 4, 2),
            "pjm": (53, 20, 8, 10, 10, 15),
        }.items():
            with self.subTest(domain=domain):
                path = LEGACY / domain / "models" / f"{domain}-dbt-model-20261018-integrated.zip"
                with zipfile.ZipFile(path) as archive:
                    manifest = json.loads(archive.read("target/manifest.json"))
                    original = yaml.safe_load(archive.read("package-contract.yml"))
                before = json.dumps(original, sort_keys=True)
                refreshed = refresh_contract(original, manifest)
                canonical, technical, dimensions, facts, summaries, applications = expected
                self.assertEqual(refreshed["inventory"]["businessModels"], {
                    "dimensions": dimensions, "facts": facts, "summaries": summaries,
                    "applications": applications, "total": dimensions + facts + summaries + applications,
                })
                self.assertEqual(refreshed["inventory"]["technicalNodes"], {"total": technical})
                self.assertEqual(refreshed["reverseModeling"]["modelSpecs"], canonical)
                self.assertEqual(refreshed["reverseModeling"]["technicalNodes"], technical)
                self.assertEqual(refreshed["package"]["dbtProject"], manifest["metadata"]["project_name"])
                self.assertEqual(json.dumps(original, sort_keys=True), before)

    def test_ods_source_models_are_counted_separately_from_business_models(self):
        manifest = {"metadata": {"project_name": "eqp"}, "nodes": {
            "model.eqp.ods": {"resource_type": "model", "columns": {"id": {}},
                              "meta": {"dts": {"modelType": "SOURCE"}}},
            "model.eqp.fact": {"resource_type": "model", "columns": {"id": {}},
                               "meta": {"dts": {"modelType": "FACT"}}},
            "model.eqp.alias": {"resource_type": "model", "columns": {},
                                "meta": {"dts": {"modelType": "FACT", "technicalOnly": True}}},
        }, "sources": {}}
        result = refresh_contract({"package": {}, "inventory": {}, "reverseModeling": {}}, manifest)
        self.assertEqual(result["reverseModeling"]["modelSpecs"], 2)
        self.assertEqual(result["inventory"]["businessModels"]["total"], 1)
        self.assertEqual(result["inventory"]["technicalNodes"]["total"], 1)


if __name__ == "__main__":
    unittest.main()
