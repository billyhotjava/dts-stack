"""The governance layout must preserve the exact business delivery, independent of tooling."""
import csv
import hashlib
import json
import unittest
from pathlib import Path

REPO = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
ASSETS = REPO / "worklog/v2.2.3/s10/datagovernance"


class GovernanceDeliveryPreservationTest(unittest.TestCase):
    def test_business_assets_are_grouped_by_governance_workflow(self):
        for name in ["01-planning", "02-ingestion", "03-modeling", "04-quality", "05-applications", "06-delivery"]:
            self.assertTrue((ASSETS / name).is_dir(), name)
        self.assertFalse((REPO / "worklog/v2.2.3/s10/it").exists())

    def test_business_payload_bytes_are_preserved(self):
        baseline = json.loads(Path(__file__).with_name("business-baseline.json").read_text())
        for entry in baseline["files"]:
            with self.subTest(source=entry["source"]):
                file = REPO / entry["destination"]
                self.assertTrue(file.is_file(), str(file))
                self.assertEqual(hashlib.sha256(file.read_bytes()).hexdigest(), entry["sha256"])

    def test_planning_codes_and_business_metadata_are_preserved(self):
        baseline = json.loads(Path(__file__).with_name("business-baseline.json").read_text())
        for entry in baseline["planningTables"]:
            file = REPO / entry["destination"]
            with file.open(encoding="utf-8-sig", newline="") as stream:
                rows = list(csv.DictReader(stream))
            self.assertEqual([{k: v for k, v in row.items() if k != "file"} for row in rows], entry["rows"])
            for row in rows:
                self.assertTrue((ASSETS / row["file"]).is_file(), row["file"])

    def test_business_directory_contains_no_engineering_scripts(self):
        self.assertTrue(ASSETS.is_dir())
        scripts = [str(p.relative_to(ASSETS)) for p in ASSETS.rglob("*") if p.suffix in [".py", ".cjs", ".sh"]]
        self.assertEqual(scripts, [])


if __name__ == "__main__":
    unittest.main()
