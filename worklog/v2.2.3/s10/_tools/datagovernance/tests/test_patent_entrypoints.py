"""Relocated patent tools must import and keep generating the approved screen."""
import importlib.util
import json
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]

class PatentEntrypointsTest(unittest.TestCase):
    def test_patent_tools_import_from_their_relocated_paths(self):
        for relative in ("generators/patent/build_integrated_package.py",
                         "generators/patent/build_patent_screen.py",
                         "validators/patent/verify_patent.py"):
            with self.subTest(tool=relative):
                spec = importlib.util.spec_from_file_location("patent_entrypoint", TOOLS / relative)
                module = importlib.util.module_from_spec(spec)
                spec.loader.exec_module(module)

    def test_generated_patent_screen_matches_the_approved_business_asset(self):
        spec = importlib.util.spec_from_file_location(
            "patent_screen_entrypoint", TOOLS / "generators/patent/build_patent_screen.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        approved = module.ASSETS / "05-applications/patent/current/s10-patent-overview.json"
        self.assertEqual(module.build_patent_screen(), json.loads(approved.read_text()))

if __name__ == "__main__":
    unittest.main()
