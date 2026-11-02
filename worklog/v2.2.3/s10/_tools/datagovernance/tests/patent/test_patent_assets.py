"""Patent acceptance: source workbook, importable warehouse, and data-bound screen."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import csv
import hashlib
import json
import re
import sys
import unittest
from pathlib import Path
import yaml

HERE = ASSETS
IT = ASSETS
sys.path.insert(0, str(IT))
from manage import read_xlsx
PROJECT = HERE / "03-modeling/patent/dbt"
MODELS = {"ods_patent_register", "stg_patent__register", "dim_patent_lifecycle_status",
          "dim_patent_type", "biz_dwd_patent_register", "biz_dws_patent_monthly", "biz_ads_patent_board"}
HEADERS = ["序号", "专利名称（中文）", "专利类型", "专利号", "申请日", "授权日",
           "首次公开日", "专利权人", "发明人", "部门", "代理公司", "状态"]
FIELDS = ["seq_no", "patent_name", "patent_type", "patent_no", "application_date", "authorization_date",
          "first_publication_date", "patentee", "inventors", "department_name", "agency_name", "patent_status"]

class PatentAssetsTest(unittest.TestCase):
    def test_official_workbook_is_unchanged(self):
        path = HERE / "02-ingestion/patent/9259_专利测试数据_20260204.xlsx"
        self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(),
                         "c08778ba818f074620d3f2ed782bb5ff0f214885236406807b28b80752bafce4")
        rows = read_xlsx(path, "Sheet1")
        self.assertEqual(rows[0], HEADERS)
        self.assertEqual(len(rows) - 1, 100)
        self.assertEqual(sum(r[11].strip() == "已授权" for r in rows[1:]), 77)

    def test_file_mapping_selects_business_sheet_and_preserves_raw_values(self):
        mapping = json.loads((HERE / "02-ingestion/patent/excel-mapping.json").read_text())
        self.assertEqual(mapping["sheetName"], "Sheet1")
        self.assertEqual(mapping["targetTable"], "ods_patent_register")
        self.assertEqual([(c["source"], c["target"]) for c in mapping["columns"]], list(zip(HEADERS, FIELDS)))
        with (HERE / "02-ingestion/patent/ods_patent_register.csv").open(encoding="utf-8-sig", newline="") as f:
            data = list(csv.reader(f))
        self.assertEqual(data[0], FIELDS)
        self.assertEqual(data[1:], read_xlsx(HERE / "02-ingestion/patent" / mapping["fileName"], "Sheet1")[1:])

    def test_warehouse_is_self_contained_and_has_expected_layers(self):
        files = list((PROJECT / "models").rglob("*.sql"))
        self.assertEqual({p.stem for p in files}, MODELS)
        for p in files:
            self.assertNotIn("source(", p.read_text(), str(p))
        config = yaml.safe_load((PROJECT / "dbt_project.yml").read_text())
        self.assertEqual(config["name"], "patent_reverse_model")
        self.assertEqual(config["on-run-start"], ["{{ ensure_date_helpers() }}"])
        self.assertFalse((PROJECT / "packages.yml").exists())
        ods = json.loads((PROJECT / "ods-tables.json").read_text())["tables"]
        self.assertEqual([t["name"] for t in ods], ["ods_patent_register"])
        self.assertEqual(ods[0]["businessColumns"], FIELDS)
        self.assertEqual(ods[0]["primaryKeys"], ["id"])

    def test_dimensions_use_stable_codes_without_merging_source_types(self):
        sql = (PROJECT / "models/dim/dim_patent_type.sql").read_text()
        for code, label in [("PT-INVENTION", "发明"), ("PT-PRACTICAL", "实用类型"),
                            ("PT-NEW", "新型"), ("PT-OTHER", "其他")]:
            self.assertIn(code, sql)
            self.assertIn(label, sql)
        self.assertNotIn("实用新型", sql)
        legacy = LEGACY / "patent/models/dbt_model/models/dim_patent_lifecycle_status.sql"
        self.assertEqual((PROJECT / "models/dim/dim_patent_lifecycle_status.sql").read_bytes(), legacy.read_bytes())

    def test_screen_binds_queries_with_bounded_results_and_declared_variables(self):
        screen = json.loads((HERE / "05-applications/patent/current/s10-patent-overview.json").read_text())
        self.assertEqual(screen["id"], "s10-patent-overview")
        self.assertEqual((screen["width"], screen["height"]), (1920, 1080))
        variables = {v["key"] for v in screen["globalVariables"]}
        self.assertEqual(variables, {"department", "patentType", "reportYear"})
        components = screen["components"]
        self.assertEqual(len({c["id"] for c in components}), len(components))
        data = [c for c in components if c.get("dataSource")]
        self.assertGreaterEqual(len(data), 15)
        for c in components:
            self.assertGreaterEqual(min(c["x"], c["y"]), 0)
            self.assertLessEqual(c["x"] + c["width"], screen["width"], c["id"])
            self.assertLessEqual(c["y"] + c["height"], screen["height"], c["id"])
        for c in data:
            sql = c["dataSource"]["sqlConfig"]
            self.assertEqual(sql["databaseId"], "{{DATABASE_ID}}")
            self.assertLessEqual(sql["queryTimeoutSeconds"], 30)
            self.assertLessEqual(sql["maxRows"], 500)
            self.assertTrue(set(re.findall(r"\{\{(\w+)\}\}", sql["query"])) <= variables)
            refs = re.findall(r"\b(?:from|join)\s+public\.((?:biz_|dim_)[a-z0-9_]+)", sql["query"], re.I)
            self.assertTrue(set(refs) <= MODELS, (c["id"], refs))
        text = json.dumps(screen, ensure_ascii=False)
        for sample in ["12586", "10234", "6892", "67.3", "受理超期预警", "同比增长"]:
            self.assertNotIn(sample, text)
        self.assertIn("待核对", text)

    def test_offline_macros_are_exact_platform_copies(self):
        repo = IT.parents[3]
        macros = list((PROJECT / "macros").glob("*.sql"))
        self.assertGreaterEqual(len(macros), 2)
        for path in macros:
            self.assertEqual(path.read_bytes(), (repo / "services/dts-dbt/macros" / path.name).read_bytes())

if __name__ == "__main__":
    unittest.main()
