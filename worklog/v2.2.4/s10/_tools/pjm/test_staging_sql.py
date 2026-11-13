"""PJM staging views must build independently of another model's shared macro artifacts."""
from pathlib import Path
import subprocess
import re
import unittest


ASSETS = Path(__file__).resolve().parents[2] / "datagovernance"
PROJECT = ASSETS / "03-modeling/pjm/dbt"


class PjmStagingSqlTest(unittest.TestCase):
    def test_each_staging_view_needs_only_config_and_ref(self):
        files = sorted((PROJECT / "models/stg").glob("stg_pm__*.sql"))
        self.assertEqual(len(files), 10)
        for path in files:
            with self.subTest(model=path.stem):
                calls = re.findall(r"\{\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*\(", path.read_text())
                self.assertEqual(set(calls), {"config", "ref"})

    def test_expanded_sql_preserves_the_delivered_business_expressions(self):
        subprocess.run(["python3", str(Path(__file__).with_name("render_staging.py")), "--check"], check=True)


if __name__ == "__main__":
    unittest.main()
