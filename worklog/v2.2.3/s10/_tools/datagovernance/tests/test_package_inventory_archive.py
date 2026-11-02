"""The inventory refresh must retain every other ZIP entry byte for byte."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import io
import json
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

import refresh_integrated_inventory as refresh


class PackageInventoryArchiveTest(unittest.TestCase):
    def test_refresh_preserves_all_original_entries_except_contract(self):
        root = LEGACY
        def git_output(arguments, **kwargs):
            if arguments[1:] == ["branch", "--show-current"]:
                return "v2.2.3\n"
            if arguments[1:] == ["status", "--porcelain"]:
                return ""
            if arguments[1:] == ["rev-parse", "HEAD"]:
                return "a" * 40 + "\n"
            raise AssertionError(arguments)
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            with patch.object(sys, "argv", ["refresh", "--output-dir", temporary]), \
                 patch.object(refresh.subprocess, "check_output", side_effect=git_output), redirect_stdout(io.StringIO()):
                refresh.main()
            records = json.loads((output / "inventory-refresh-evidence.json").read_text())
            self.assertEqual(len(records), 2)
            for domain in ["eqp", "pjm"]:
                with zipfile.ZipFile(root / domain / "models" / f"{domain}-dbt-model-20261018-integrated.zip") as before, \
                     zipfile.ZipFile(output / f"{domain}-dbt-model-20261019-integrated.zip") as after:
                    self.assertEqual(before.namelist(), after.namelist())
                    for name in before.namelist():
                        if name != "package-contract.yml":
                            self.assertEqual(before.read(name), after.read(name), name)


if __name__ == "__main__":
    unittest.main()
