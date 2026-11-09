"""The special package cannot accidentally include the historical finance project or online dependencies."""
import importlib.util
import json
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

TOOLS = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("research_contract_package", TOOLS / "generators/research_contract/build_standalone_package.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class ResearchContractStandaloneTest(unittest.TestCase):
    def test_prepares_only_new_screen_models_and_one_ods_landing_contract(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp) / "project"
            builder.prepare(project)
            self.assertEqual({p.stem for p in (project / "models").rglob("*.sql")}, builder.MODELS)
            landing = json.loads((project / "file-ods-contract.json").read_text())
            self.assertEqual(set(landing["landingSql"]), {"ods_finance_research_contract"})
            metadata = builder.yaml.safe_load((project / "models/fin_research_contract.yml").read_text())
            for model in metadata["models"]:
                for field in model["columns"]:
                    if field["name"] == "etl_time":
                        self.assertEqual(field["data_type"], "timestamp")

    def test_rejects_a_historical_finance_model(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "source"
            shutil.copytree(builder.SOURCE, source)
            (source / "models/biz_dwd_budget.sql").write_text("select 1")
            with patch.object(builder, "SOURCE", source), self.assertRaisesRegex(ValueError, "only the four"):
                builder.prepare(Path(tmp) / "project")

    def test_rejects_the_finance_project_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "source"
            shutil.copytree(builder.SOURCE, source)
            path = source / "dbt_project.yml"
            path.write_text(path.read_text().replace("research_contract_analytics", "finance_analytics"))
            with patch.object(builder, "SOURCE", source), self.assertRaisesRegex(ValueError, "own dbt project"):
                builder.prepare(Path(tmp) / "project")

    def test_rejects_a_dependency_requiring_an_online_dbt_install(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = Path(tmp) / "source"
            shutil.copytree(builder.SOURCE, source)
            (source / "packages.yml").write_text("packages:\n- package: dbt-labs/dbt_utils\n  version: 1.0.0\n")
            with patch.object(builder, "SOURCE", source), self.assertRaisesRegex(ValueError, "no dbt package dependencies"):
                builder.prepare(Path(tmp) / "project")


if __name__ == "__main__":
    unittest.main()
