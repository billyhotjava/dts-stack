"""Keep the finance ODS model and Excel landing definitions in sync."""

import ast
import json
import re
import unittest

import yaml
from test_parsers import ROOT


class FinanceOdsContractTest(unittest.TestCase):
    def test_both_packages_keep_business_text_and_fixed_technical_types(self):
        contract_table = "ods_finance_research_contract"
        landing_by_package = {}
        for domain, expected_tables, expected_business_columns in (
            ("finance", 5, 43),
            ("research-contract", 1, 10),
        ):
            project = ROOT / domain / "dbt"
            ods = project / "models" / "ods"
            tables = json.loads((project / "ods-tables.json").read_text())["tables"]
            landing = json.loads((project / "file-ods-contract.json").read_text())
            models = {
                model["name"]: {column["name"]: column["data_type"] for column in model["columns"]}
                for path in ods.glob("*.yml")
                for model in yaml.safe_load(path.read_text())["models"]
            }
            technical = {column["name"]: column["data_type"] for column in landing["technicalColumns"]}
            self.assertEqual(technical["_dts_source_file"], "varchar(500)")
            self.assertEqual(landing["businessStringType"], "text")
            self.assertEqual(len(tables), expected_tables)
            self.assertEqual(set(models), {table["name"] for table in tables})

            business_columns = 0
            for table in tables:
                name = table["name"]
                with self.subTest(domain=domain, table=name):
                    columns = {column["name"]: column["data_type"] for column in table["columns"]}
                    business = columns.keys() - technical.keys() - {"id"}
                    business_columns += len(business)
                    self.assertTrue(all(columns[field] == "text" for field in business))
                    self.assertEqual({field: columns[field] for field in technical}, technical)
                    self.assertEqual(models[name], columns)
                    sql = (ods / f"{name}.sql").read_text()
                    configured = ast.literal_eval(sql.split("dts_columns=", 1)[1].split(", dts_primary_keys=", 1)[0])
                    self.assertEqual({column["name"]: column["data_type"] for column in configured}, columns)
                    self.assertEqual(
                        {field: data_type for data_type, field in re.findall(r"cast\(null as (.*?)\) as (\w+)", sql)},
                        columns,
                    )
                    statements = landing["landingSql"][name]["preSql"]
                    for field in business:
                        declaration = f'"{field}" text'
                        self.assertEqual(sum(declaration in statement.lower() for statement in statements), 3)
                    self.assertNotIn('"_dts_source_file" text', "\n".join(statements).lower())

            self.assertEqual(business_columns, expected_business_columns)
            landing_by_package[domain] = (models[contract_table], landing["landingSql"][contract_table])
        self.assertEqual(landing_by_package["finance"], landing_by_package["research-contract"])

    def test_eqp_and_patent_keep_business_text_and_fixed_technical_types(self):
        for domain, schema, expected_tables, expected_business_columns in (
            ("eqp", "models/ods/schema.yml", 4, 38),
            ("patent", "models/schema.yml", 1, 12),
        ):
            project = ROOT / domain / "dbt"
            ods = project / "models" / "ods"
            tables = json.loads((project / "ods-tables.json").read_text())["tables"]
            landing = json.loads((project / "file-ods-contract.json").read_text())
            models = {
                model["name"]: {column["name"]: column["data_type"] for column in model["columns"]}
                for model in yaml.safe_load((project / schema).read_text())["models"]
                if model["name"].startswith("ods_")
            }
            technical = {column["name"]: column["data_type"] for column in landing["technicalColumns"]}
            self.assertEqual(technical["_dts_source_file"], "varchar(500)")
            self.assertEqual(landing["businessStringType"], "text")
            self.assertEqual(len(tables), expected_tables)
            self.assertEqual(set(models), {table["name"] for table in tables})

            business_columns = 0
            for table in tables:
                name = table["name"]
                with self.subTest(domain=domain, table=name):
                    columns = {column["name"]: column["data_type"] for column in table["columns"]}
                    business = columns.keys() - technical.keys() - {"id"}
                    business_columns += len(business)
                    self.assertTrue(all(columns[field] == "text" for field in business))
                    self.assertEqual({field: columns[field] for field in technical}, technical)
                    self.assertEqual(models[name], columns)
                    sql = (ods / f"{name}.sql").read_text()
                    configured = ast.literal_eval(sql.split("dts_columns=", 1)[1].split(", dts_primary_keys=", 1)[0])
                    self.assertEqual({column["name"]: column["data_type"] for column in configured}, columns)
                    self.assertEqual(
                        {field: data_type for data_type, field in re.findall(r"cast\(null as (.*?)\) as (\w+)", sql)},
                        columns,
                    )
                    statements = landing["landingSql"][name]["preSql"]
                    for field in business:
                        self.assertEqual(sum(f'"{field}" text' in statement.lower() for statement in statements), 3)
                    self.assertNotIn('"_dts_source_file" text', "\n".join(statements).lower())
            self.assertEqual(business_columns, expected_business_columns)

    def test_reverse_modeling_counts_match_inventory(self):
        # The platform import check rejects the package when these counts disagree.
        for path in sorted(ROOT.glob("*/dbt/package-contract.yml")):
            contract = yaml.safe_load(path.read_text(encoding="utf-8"))
            reverse = contract.get("reverseModeling") or {}
            if "technicalNodes" not in reverse:
                continue
            with self.subTest(domain=path.parts[-3]):
                inventory = contract["inventory"]
                self.assertEqual(reverse["technicalNodes"], inventory["technicalNodes"]["total"])
                self.assertEqual(reverse["modelSpecs"], inventory["modelSpecs"])
