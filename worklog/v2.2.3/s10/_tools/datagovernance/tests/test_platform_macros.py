"""Generated packages keep platform macros as exact copies and never shadow a platform macro name."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import importlib.util
import shutil
import tempfile
import unittest
from pathlib import Path

ROOT = ASSETS
def module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


platform_macros = module("platform_macros_test", ROOT / '../_tools/datagovernance/platform_macros.py')


class PlatformMacrosTest(unittest.TestCase):
    def test_generated_projects_carry_only_exact_platform_copies(self):
        builder = module("pjm_package_macro_test", ROOT / "../_tools/datagovernance/generators/pjm/build_integrated_package.py")
        other = module("other_package_macro_test", ROOT / '../_tools/datagovernance/generators/build_other_domain_packages.py')
        for domain in ("pjm", "eqp", "finance", "patent"):
            with self.subTest(domain=domain), tempfile.TemporaryDirectory() as work:
                project = Path(work)
                if domain in ("pjm", "eqp"):
                    builder.prepare_project(LEGACY / "pjm/models", project, domain)
                else:
                    (shutil.copytree(ASSETS / "03-modeling/patent/dbt", project, dirs_exist_ok=True) if domain == "patent" else other.extract(domain, project))
                copies = platform_macros.check(project)
                self.assertTrue(all(path.startswith("macros/") for path in copies))
                sql = "".join(path.read_text() for path in project.rglob("*.sql"))
                self.assertNotIn("parse_date_safe", sql)
                if domain == "pjm":
                    self.assertTrue((project / "macros/pjm_parse_date.sql").is_file())
                    self.assertEqual(sql.count("pjm_parse_date("), 52)

    def test_shadowing_drift_and_dependency_declarations_are_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            project = Path(work)
            (project / "macros").mkdir()
            shutil.copy(platform_macros.PLATFORM_MACROS / "nullif_placeholder.sql", project / "macros/nullif_placeholder.sql")
            self.assertEqual(list(platform_macros.check(project)), ["macros/nullif_placeholder.sql"])

            (project / "macros/parse_date_safe.sql").write_text("{% macro parse_date_safe(expr) %}{{ expr }}::date{% endmacro %}\n")
            with self.assertRaisesRegex(ValueError, "redefines platform macro"):
                platform_macros.check(project)
            (project / "macros/parse_date_safe.sql").unlink()

            (project / "macros/nullif_placeholder.sql").write_text("{% macro nullif_placeholder(expr) %}{{ expr }}{% endmacro %}\n")
            with self.assertRaisesRegex(ValueError, "differs from services/dts-dbt/macros"):
                platform_macros.check(project)
            (project / "macros/nullif_placeholder.sql").unlink()

            (project / "packages.yml").write_text("packages:\n  - package: dbt-labs/dbt_utils\n    version: 1.4.1\n")
            with self.assertRaisesRegex(ValueError, "no dbt package dependencies"):
                platform_macros.check(project)


if __name__ == "__main__":
    unittest.main()
