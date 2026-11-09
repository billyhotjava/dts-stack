"""Every dbt data test of the generated IT packages warns instead of failing the build (06patch alignment)."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import importlib.util
import tempfile
import shutil
import unittest
from pathlib import Path

ROOT = ASSETS
def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


quality_warn = module("quality_warn_test", ROOT / '../_tools/datagovernance/quality_warn.py')


class QualityWarnTest(unittest.TestCase):
    def test_generated_projects_downgrade_every_erroring_test_once(self):
        builder = module("pjm_package_warn_test", ROOT / "../_tools/datagovernance/generators/pjm/build_integrated_package.py")
        other = module("other_package_warn_test", ROOT / '../_tools/datagovernance/generators/build_other_domain_packages.py')
        # Tests that already warned in the 2026-10-20 packages are left as they were.
        expected = {"pjm": (73, 82), "eqp": (13, 48), "finance": (87, 0), "patent": (0, 19)}
        for domain, (downgraded, already) in expected.items():
            with self.subTest(domain=domain), tempfile.TemporaryDirectory() as work:
                project = Path(work)
                if domain in ("pjm", "eqp"):
                    builder.prepare_project(LEGACY / "pjm/models", project, domain)
                else:
                    (shutil.copytree(ASSETS / "03-modeling/patent/dbt", project, dirs_exist_ok=True) if domain == "patent" else other.extract(domain, project))
                counts = quality_warn.downgrade(project)
                self.assertEqual((counts["downgraded"], counts["alreadyWarn"]), (downgraded, already))
                self.assertEqual(quality_warn.downgrade(project)["downgraded"], 0)

    def test_entries_keep_their_arguments_and_gain_warn(self):
        counts = {"downgraded": 0, "alreadyWarn": 0}
        document = quality_warn.warn_document({"models": [{"name": "m", "tests": ["unique"], "columns": [
            {"name": "c", "data_tests": [{"accepted_values": {"values": ["A"], "config": {"severity": "error"}}},
                                         {"not_null": {"severity": "error"}},
                                         {"unique": {"config": {"severity": "warn", "where": "c > 0"}}}]}]}]}, counts)
        model = document["models"][0]
        self.assertEqual(model["tests"], [{"unique": {"config": {"severity": "warn"}}}])
        self.assertEqual(model["columns"][0]["data_tests"], [
            {"accepted_values": {"values": ["A"], "config": {"severity": "warn"}}},
            {"not_null": {"config": {"severity": "warn"}}},
            {"unique": {"config": {"severity": "warn", "where": "c > 0"}}},
        ])
        self.assertEqual(counts, {"downgraded": 3, "alreadyWarn": 1})

    def test_parsed_manifests_must_not_keep_an_erroring_test(self):
        manifest = {"nodes": {"test.p.a": {"unique_id": "test.p.a", "resource_type": "test", "config": {"severity": "WARN"}},
                              "model.p.m": {"unique_id": "model.p.m", "resource_type": "model", "config": {}}}}
        self.assertEqual(quality_warn.require_warn(manifest), 1)
        manifest["nodes"]["test.p.b"] = {"unique_id": "test.p.b", "resource_type": "test", "config": {"severity": "ERROR"}}
        with self.assertRaisesRegex(ValueError, "test.p.b"):
            quality_warn.require_warn(manifest)


if __name__ == "__main__":
    unittest.main()
