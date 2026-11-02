"""Check delivered ODS declarations against the current file landing schema."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import ast
import importlib.util
import tempfile
import unittest
from pathlib import Path

ROOT = ASSETS
def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result

class OdsPackageAlignmentTest(unittest.TestCase):
    def test_pjm_and_eqp_generated_source_matches_file_landing(self):
        builder = module("pjm_package_test", ROOT / "../_tools/datagovernance/generators/pjm/build_integrated_package.py")
        for domain in ("eqp", "pjm"):
            with self.subTest(domain=domain), tempfile.TemporaryDirectory() as work:
                project = Path(work)
                builder.prepare_project(LEGACY / "pjm/models", project, domain)
                self.check_columns(project)

    def test_finance_generated_source_matches_file_landing(self):
        builder = module("other_package_test", ROOT / '../_tools/datagovernance/generators/build_other_domain_packages.py')
        with tempfile.TemporaryDirectory() as work:
            builder.extract("finance", Path(work))
            self.check_columns(Path(work))

    def check_columns(self, project):
        for path in (project / "models/ods").glob("*.sql"):
            call = ast.parse(path.read_text().splitlines()[0][3:-3].strip(), mode="eval").body
            config = {k.arg: ast.literal_eval(k.value) for k in call.keywords}
            fields = {c["name"]: c for c in config["dts_columns"]}
            with self.subTest(model=path.stem):
                self.assertEqual("varchar(200)", fields["_dts_source_system"]["data_type"])
                self.assertNotIn("default", fields["_dts_source_system"])
                self.assertEqual("varchar(64)", fields["_dts_task_id"]["data_type"])
                self.assertEqual(["id"], config["dts_primary_keys"])
                for name, field in fields.items():
                    if not name.startswith("_dts_") and name != "id":
                        self.assertEqual("varchar(500)", field["data_type"])

if __name__ == "__main__":
    unittest.main()
