"""Generated offline SQL must satisfy the 1107 static dependency boundary."""
import importlib.util
from pathlib import Path
import re
import unittest
from test_parsers import ROOT, DOMAINS

path = ROOT.parents[1] / "_tools/pjm/render_staging.py"
spec = importlib.util.spec_from_file_location("dts_staging_renderer", path)
renderer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(renderer)

class SourceCompilerTest(unittest.TestCase):
    def test_all_business_helpers_are_expanded_without_losing_ref_dependencies(self):
        for domain in DOMAINS:
            project = ROOT / domain / "dbt"
            for source in sorted((project / "models").rglob("*.sql")):
                if source.parent.name == "ods":
                    continue
                with self.subTest(domain=domain, model=source.stem):
                    original = source.read_text()
                    generated = renderer.render(original, project)
                    calls = set(re.findall(r"\{\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*\(", generated))
                    self.assertLessEqual(calls, {"config", "ref"})
                    self.assertNotIn("{%", generated)
                    refs = lambda text: set(re.findall(r"\bref\(\s*['\"](\w+)['\"]", text))
                    self.assertEqual(refs(original), refs(generated))
                    self.assertTrue(all(line == line.rstrip() for line in generated.splitlines()))

if __name__ == "__main__":
    unittest.main()
