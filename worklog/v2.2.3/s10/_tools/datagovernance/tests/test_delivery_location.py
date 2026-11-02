"""Delivery registration must write the new business layout without changing ZIP bytes."""
import importlib.util
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
sys.path.insert(0, str(TOOLS / "generators"))
from asset_paths import ASSETS
import deliver_model_packages as delivery

class DeliveryLocationTest(unittest.TestCase):
    def test_registers_exact_package_and_source_snapshot_in_the_governance_workflow(self):
        current = json.loads((ASSETS / "06-delivery/delivery-manifest.json").read_text())["modelPackages"]["patent"]
        archive = ASSETS / current["package"]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "formal-output"
            source.mkdir()
            shutil.copyfile(archive, source / archive.name)
            shutil.copyfile(archive.with_name(archive.name + ".sha256"), source / (archive.name + ".sha256"))
            shutil.copyfile(ASSETS / current["buildEvidence"], source / "patent-integrated-build-evidence.json")
            output = root / "business-assets"
            (output / "patent/models").mkdir(parents=True)
            (output / "06-delivery/packages/patent").mkdir(parents=True)
            manifest = {"files": [], "modelPackages": {}}
            with patch.object(delivery, "IT", output):
                result = delivery.deliver("patent", "20261101-r3", source, manifest)
            self.assertEqual(result["package"], "06-delivery/packages/patent/" + archive.name)
            self.assertEqual(result["currentSourceDirectory"], "03-modeling/patent/dbt")
            self.assertEqual((output / result["package"]).read_bytes(), archive.read_bytes())
            self.assertEqual((output / result["currentSourceDirectory"] / "models/dws/biz_dws_patent_monthly.sql").read_bytes(),
                             (ASSETS / "03-modeling/patent/dbt/models/dws/biz_dws_patent_monthly.sql").read_bytes())

if __name__ == "__main__":
    unittest.main()
