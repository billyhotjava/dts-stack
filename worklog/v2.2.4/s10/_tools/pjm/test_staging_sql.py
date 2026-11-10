"""PJM staging views must build independently of another model's shared macro artifacts."""
from pathlib import Path
import io
import subprocess
import re
import unittest
import zipfile

from jinja2 import Environment, StrictUndefined

ASSETS = Path(__file__).resolve().parents[2] / "datagovernance"
PROJECT = ASSETS / "03-modeling/pjm/dbt"
BASELINE = io.BytesIO(subprocess.check_output([
    "git", "-C", str(ASSETS), "show",
    "7e74cb1c6:worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261110-integrated.zip",
]))
NAMES = ("nullif_placeholder", "parse_numeric_safe", "pjm_parse_date")


class PjmStagingSqlTest(unittest.TestCase):
    def test_each_staging_view_needs_only_config_and_ref(self):
        files = sorted((PROJECT / "models/stg").glob("stg_pm__*.sql"))
        self.assertEqual(len(files), 10)
        for path in files:
            with self.subTest(model=path.stem):
                calls = re.findall(r"\{\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*\(", path.read_text())
                self.assertEqual(set(calls), {"config", "ref"})

    def test_expanded_sql_preserves_the_delivered_business_expressions(self):
        environment = Environment(undefined=StrictUndefined, keep_trailing_newline=True)
        with zipfile.ZipFile(BASELINE) as archive:
            module = environment.from_string("\n".join(
                archive.read("macros/" + name + ".sql").decode() for name in NAMES
            )).module
            context = {name: getattr(module, name) for name in NAMES}
            context.update(config=lambda **kwargs: "", ref=lambda name: name)
            for path in sorted((PROJECT / "models/stg").glob("stg_pm__*.sql")):
                with self.subTest(model=path.stem):
                    original = archive.read(path.relative_to(PROJECT).as_posix()).decode()
                    expected = environment.from_string(original).render(**context)
                    actual = environment.from_string(path.read_text()).render(**context)
                    self.assertEqual(actual, expected)


if __name__ == "__main__":
    unittest.main()
