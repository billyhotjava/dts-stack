"""S10DC-201/202/204/205: delivery SQL and layout regression in a disposable PostgreSQL instance.
No deployment data is modified. Requires a locally available postgres:17.4 image and Docker.
"""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import json
import re
import subprocess
import time
import unittest
from pathlib import Path

ROOT = ASSETS
EQP = next((ROOT / "05-applications/eqp").glob("*tracking*20261026-r3.json"))
FIN = ROOT / "05-applications/finance"
if (FIN / "current").exists():
    FIN /= "current"
OPTIONAL = re.compile(r"\[\[(.*?)\]\]", re.S)
VARIABLE = re.compile(r"\{\{(\w+)\}\}")

def render(sql, values):
    sql = OPTIONAL.sub(lambda m: m.group(1) if all(values.get(k) for k in VARIABLE.findall(m.group(1))) else "", sql)
    return VARIABLE.sub(lambda m: "'" + values[m.group(1)].replace("'", "''") + "'", sql).replace("public.biz_", "biz_")

class DeliveryRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        subprocess.run(["docker", "image", "inspect", "postgres:17.4"], check=True, stdout=subprocess.DEVNULL)
        cls.container = subprocess.check_output(["docker", "run", "-d", "--network", "none",
            "-e", "POSTGRES_HOST_AUTH_METHOD=trust", "postgres:17.4"], text=True).strip()
        try:
            for _ in range(30):
                if subprocess.run(["docker", "exec", cls.container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                    break
                time.sleep(0.5)
            else:
                raise RuntimeError("test PostgreSQL did not become ready")
        except BaseException:
            subprocess.run(["docker", "rm", "-f", cls.container], stdout=subprocess.DEVNULL)
            raise

    @classmethod
    def tearDownClass(cls):
        subprocess.run(["docker", "rm", "-f", cls.container], check=True, stdout=subprocess.DEVNULL)

    def query(self, fixture, query, values=None):
        sql = fixture + "\nSELECT COALESCE(jsonb_agg(q), '[]'::jsonb)::text FROM (" + render(query, values or {}) + ") q;"
        done = subprocess.run(["docker", "exec", "-i", self.container, "psql", "-h", "127.0.0.1", "-U", "postgres", "-XqAt",
            "-v", "ON_ERROR_STOP=1"], input=sql, text=True, capture_output=True)
        self.assertEqual(done.returncode, 0, done.stderr)
        return json.loads(done.stdout.strip().splitlines()[-1])

    def eqp_query(self, values=None):
        screen = json.loads(EQP.read_text())
        sql = next(c for c in screen["components"] if c["id"] == "eqp-overdue-table")["dataSource"]["sqlConfig"]["query"]
        fixture = """
CREATE TEMP TABLE biz_ads_eqp_tracking_board (task_no text, display_order int, task_name text,
  capability_deadline date, resp_unit text, resp_person text, is_leaf boolean, accept_actual_date date,
  root_task_no text, health_label text);
INSERT INTO biz_ads_eqp_tracking_board VALUES
 ('A',1,'节点逾期',CURRENT_DATE-10,'一部','设备负责人',true,null,'A','正常'),
 ('B',2,'后墙逾期',CURRENT_DATE-5,'一部','后墙负责人',true,null,'B','正常'),
 ('C',3,'已经完成',CURRENT_DATE-5,'一部','完成负责人',true,CURRENT_DATE-1,'C','正常'),
 ('D',4,'未来节点',CURRENT_DATE+5,'一部','未来负责人',true,null,'D','正常'),
 ('E',5,'当天到期',CURRENT_DATE,'一部','当天负责人',true,null,'E','正常'),
 ('F',6,'其他单位',CURRENT_DATE-1,'二部','其他负责人',true,null,'F','关注');
CREATE TEMP TABLE biz_dwd_eqp_milestone (task_no text, display_order int, milestone_seq int, task_name text,
 milestone_label text, plan_finish_date date, actual_finish_date date, is_required boolean,
 resp_unit text, resp_person text, root_task_no text);
INSERT INTO biz_dwd_eqp_milestone VALUES
 ('A',1,1,'节点逾期','合同签署',CURRENT_DATE-3,null,true,'一部','节点负责人','A'),
 ('C',3,1,'已经完成','合同签署',CURRENT_DATE-5,CURRENT_DATE-1,true,'一部','完成负责人','C'),
 ('D',4,1,'未来节点','合同签署',CURRENT_DATE+2,null,true,'一部','未来负责人','D'),
 ('E',5,1,'当天到期','合同签署',CURRENT_DATE,null,true,'一部','当天负责人','E');
"""
        return self.query(fixture, sql, values)

    def test_overdue_union_has_responsible_person_in_both_branches(self):
        rows = self.eqp_query()
        self.assertEqual([r["逾期天数"] for r in rows], [5, 3, 1])
        self.assertEqual([r["责任人"] for r in rows], ["后墙负责人", "节点负责人", "其他负责人"])
        self.assertEqual(len(rows), 3)  # A is not duplicated by the back-wall arm.

    def test_overdue_filters_and_date_boundaries(self):
        self.assertEqual(len(self.eqp_query({"respUnit": "一部"})), 2)
        rows = self.eqp_query({"respUnit": "一部", "rootDeviceNo": "A", "healthLabel": "正常"})
        self.assertEqual([r["设备"] for r in rows], ["节点逾期"])
        self.assertEqual(self.eqp_query({"respUnit": "不存在"}), [])

    def test_equipment_layout_keeps_full_width_and_swaps_bottom_cards(self):
        components = {c["id"]: c for c in json.loads(EQP.read_text())["components"]}
        self.assertGreaterEqual(components["eqp-gantt"]["width"], 1800)
        self.assertLess(components["eqp-milestone-bar"]["x"], components["eqp-funding-bar"]["x"])
        self.assertIn("eqp-contract-popup", components)

    def test_all_four_finance_filters_fit_the_header_without_overlapping(self):
        files = list(FIN.glob("s10-fin-*.json"))
        self.assertEqual(len(files), 4)
        for file in files:
            with self.subTest(file=file.name):
                spec = json.loads(file.read_text())
                title = next(c for c in spec["components"] if c["id"].endswith("-header-title"))
                date = next(c for c in spec["components"] if c["id"].endswith("-header-date"))
                filters = sorted([c for c in spec["components"] if c["type"] == "filter-select"], key=lambda c: c["x"])
                self.assertEqual(len(filters), 3)
                previous_end = title["x"] + title["width"]
                for c in filters:
                    self.assertGreaterEqual(c["x"], previous_end)
                    self.assertGreaterEqual(c["y"], 16)
                    self.assertLessEqual(c["y"] + c["height"], 108)
                    previous_end = c["x"] + c["width"]
                self.assertLessEqual(previous_end, date["x"])

    def fund_query(self, data, values=None):
        spec = json.loads((FIN / "s10-fin-research-fund.json").read_text())
        chart = next(c for c in spec["components"] if c["id"] == "fr-chart-channel")
        self.assertEqual(chart["config"]["valueSuffix"], "%")
        fixture = """CREATE TEMP TABLE biz_ads_research_fund_status
        (channel text,total_fund numeric,dept_name text,is_major_project boolean,cycle_start_date date,cycle_end_date date);
        """ + data
        return self.query(fixture, chart["dataSource"]["sqlConfig"]["query"], values)

    def test_radar_uses_all_channels_in_the_denominator(self):
        rows = self.fund_query("""INSERT INTO biz_ads_research_fund_status
        SELECT '渠道'||n,10,'一室',true,'2026-01-01','2026-12-31' FROM generate_series(1,7) n;""")
        self.assertEqual(len(rows), 7)
        self.assertTrue(all(r["fund_share_pct"] == 14.29 and r["max"] == 100 for r in rows))
        self.assertAlmostEqual(sum(r["fund_share_pct"] for r in rows), 100, delta=0.04)

    def test_radar_recalculates_denominator_after_filters(self):
        data = """INSERT INTO biz_ads_research_fund_status VALUES
          ('国家',10,'一室',true,'2026-01-01','2026-12-31'),
          ('自筹',30,'一室',true,'2026-01-01','2026-12-31'),
          ('其他',60,'二室',false,'2026-01-01','2026-12-31');"""
        rows = self.fund_query(data, {"filterDept": "一室"})
        self.assertEqual(sorted(r["fund_share_pct"] for r in rows), [25,75])
        rows = self.fund_query(data, {"filterYear": "2026", "filterMajor": "true"})
        self.assertEqual(sorted(r["fund_share_pct"] for r in rows), [25,75])

    def test_radar_zero_and_empty_datasets(self):
        rows = self.fund_query("""INSERT INTO biz_ads_research_fund_status VALUES
         ('国家',0,'一室',true,'2026-01-01','2026-12-31');""")
        self.assertEqual(rows[0]["fund_share_pct"], 0)
        self.assertEqual(self.fund_query(""), [])

if __name__ == "__main__":
    unittest.main(verbosity=2)
