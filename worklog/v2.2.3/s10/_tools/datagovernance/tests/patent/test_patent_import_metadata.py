"""Validate portable patent metadata required by the platform import contract."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

from pathlib import Path
import unittest
import yaml

ROOT = ASSETS / "03-modeling/patent/dbt"

class PatentImportMetadataTest(unittest.TestCase):
    def setUp(self):
        self.models = yaml.safe_load((ROOT / "models/schema.yml").read_text())["models"]

    def test_application_models_declare_a_nonempty_consumption_scenario(self):
        applications = [m for m in self.models
                        if m.get("config", {}).get("meta", {}).get("dts", {}).get("modelType") == "APPLICATION"]
        self.assertEqual(len(applications), 1)
        for model in applications:
            scenarios = model["config"]["meta"]["dts"].get("consumptionScenarios", [])
            self.assertTrue(scenarios and all(isinstance(s, str) and s.strip() for s in scenarios),
                            model["name"] + ": APPLICATION import requires a consumption scenario")

    def test_model_metadata_preserves_stable_identities_and_field_roles(self):
        canonical = [m for m in self.models
                     if m.get("config", {}).get("meta", {}).get("dts", {}).get("modelType")]
        self.assertEqual(len(canonical), 6)
        for model in canonical:
            config = model["config"]
            meta = config["meta"]["dts"]
            self.assertEqual(set(meta["fieldRoles"]), {c["name"] for c in model["columns"]}, model["name"])
            self.assertTrue(meta["grain"]["statement"].strip(), model["name"])
            self.assertTrue(set(meta["grain"]["keys"]) <= set(meta["fieldRoles"]), model["name"])
            self.assertFalse(config.get("database") or config.get("schema"), model["name"])
        lifecycle = next(m for m in canonical if m["name"] == "dim_patent_lifecycle_status")
        self.assertEqual(lifecycle["config"]["meta"]["dts"]["dimensionDefinitionCode"],
                         "dim_89b157adafb64a4cb64f179207530243")
        self.assertEqual(yaml.safe_load((ROOT / "dbt_project.yml").read_text())["name"], "patent_reverse_model")

if __name__ == "__main__":
    unittest.main()
