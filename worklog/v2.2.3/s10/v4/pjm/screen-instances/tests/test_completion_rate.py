"""Execute the delivered screen SQL against an isolated PostgreSQL fixture.
Run: python3 <this-file> --container <disposable-postgres-container>
Never point the container argument at a DTS business database.
"""
import argparse
import json
import re
import subprocess
import unittest
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--container", required=True)
options, remaining = parser.parse_known_args()
ROOT = Path(subprocess.check_output(["git", "rev-parse", "--show-toplevel"], universal_newlines=True).strip())
SCREENS = ROOT / "worklog/v2.2.3/s10/it/pjm/screens/current/project-management"
if not SCREENS.exists():
    SCREENS = ROOT / "worklog/v2.2.3/s10/v4/pjm/screen-instances"
CARDS = [("gpmc-overview-v4.json", "ov4-kpi-completion-rate"), ("gpmc-execution-board-v4.json", "gpmc-execution-kpi-completion")]
TITLE = "节点完成率（含周期外完成）"

def sql(query):
    # The disposable database name deliberately differs from all product databases.
    return subprocess.check_output(["docker", "exec", "-i", options.container, "psql",
        "-U", "postgres", "-d", "s10dc189_fixture", "-X", "-A", "-t", "-v", "ON_ERROR_STOP=1"],
        input=query, universal_newlines=True).strip()

def card(filename, identity):
    return next(c for c in json.loads((SCREENS / filename).read_text())["components"] if c["id"] == identity)

def render(query, values):
    def block(match):
        names = re.findall(r"{{(\w+)}}", match.group(1))
        return match.group(1) if all(values.get(name) for name in names) else ""
    query = re.sub(r"\[\[(.*?)\]\]", block, query, flags=re.S)
    # Historical exports encode SQL identifier quotes twice.
    query = query.replace(chr(92) + '"', '"')
    return re.sub(r"{{(\w+)}}", lambda m: "'" + values[m.group(1)].replace("'", "''") + "'", query)

def node(planned, actual=None, done=False, pending=False, dept="A", project="P1", risk="HIGH"):
    return (planned, actual, done, pending, dept, project, risk)

def seed(nodes):
    rows = []
    for planned, actual, done, pending, dept, project, risk in nodes:
        vals = [planned, actual, done, pending, dept, project, risk]
        rows.append("(" + ",".join("NULL" if v is None else str(v).lower() if isinstance(v, bool)
            else "'" + v.replace("'", "''") + "'" for v in vals) + ")")
    sql("TRUNCATE public.biz_dwd_project_node_v2;")
    if rows:
        sql("INSERT INTO public.biz_dwd_project_node_v2(plan_date,actual_date,is_completed,is_pending_normal,dept,project_no,risk_level) VALUES " + ",".join(rows) + ";")

class CompletionRate(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sql("""
CREATE TABLE IF NOT EXISTS public.biz_dwd_project_node_v2 (
 plan_date date, actual_date date, is_completed boolean, is_pending_normal boolean,
 dept text, project_no text, risk_level text,
 plan_month text GENERATED ALWAYS AS (NULL::text) STORED,
 is_on_time boolean GENERATED ALWAYS AS (is_completed AND actual_date <= plan_date) STORED,
 is_overdue_completed boolean GENERATED ALWAYS AS (is_completed AND actual_date > plan_date) STORED
);
CREATE OR REPLACE VIEW public.biz_dws_progress_monthly_v2 AS
WITH plans AS (
 SELECT project_no,to_char(plan_date,'YYYY-MM') plan_month,
 count(*) FILTER(WHERE NOT is_completed) incomplete_cnt,
 count(*) FILTER(WHERE is_completed) completed_cnt,
 count(*) FILTER(WHERE NOT is_pending_normal) due_cnt
 FROM public.biz_dwd_project_node_v2 GROUP BY 1,2
), outside AS (
 SELECT project_no,to_char(actual_date,'YYYY-MM') plan_month,count(*) outside_completed_cnt
 FROM public.biz_dwd_project_node_v2 WHERE is_completed
 AND to_char(actual_date,'YYYY-MM') <> to_char(plan_date,'YYYY-MM') GROUP BY 1,2
)
SELECT coalesce(p.project_no,o.project_no) project_no,coalesce(p.plan_month,o.plan_month) plan_month,
coalesce(p.incomplete_cnt,0) incomplete_cnt,coalesce(p.completed_cnt,0)+coalesce(o.outside_completed_cnt,0) completed_total_cnt,
coalesce(p.due_cnt,0) due_cnt,coalesce(o.outside_completed_cnt,0) outside_completed_cnt
FROM plans p FULL JOIN outside o USING(project_no,plan_month);
CREATE TABLE IF NOT EXISTS public.biz_dws_quality_monthly_v2(period_month text,open_issue_cnt int);
CREATE TABLE IF NOT EXISTS public.biz_dws_tech_state_monthly_v2(period_month text,reform_pending_i_ii int);
CREATE TABLE IF NOT EXISTS public.biz_dws_risk_monthly_v2(period_month text,high_cnt int);
""")
        # PostgreSQL date formatting is STABLE, so keep plan_month as fixture input.
        sql("ALTER TABLE public.biz_dwd_project_node_v2 ALTER COLUMN plan_month DROP EXPRESSION IF EXISTS;")

    def rates(self, nodes, expected, **parameters):
        seed(nodes)
        sql("UPDATE public.biz_dwd_project_node_v2 SET plan_month=to_char(plan_date,'YYYY-MM');")
        values = dict(dateFrom="2026-01-01", dateTo="2026-02-28", deptId="", projectNo="", riskLevel="")
        values.update(parameters)
        for filename, identity in CARDS:
            c = card(filename, identity)
            query = render(c["dataSource"]["sqlConfig"]["query"], values)
            result = json.loads(sql("SELECT row_to_json(result) FROM (" + query.rstrip(";") + ") result;"))
            field = c["config"].get("valueField") or next(iter(result))
            value = result[field]
            with self.subTest(screen=filename, parameters=values):
                if expected is None:
                    self.assertIsNone(value)
                else:
                    self.assertAlmostEqual(value, expected, places=2)

    def test_shared_name_and_definition(self):
        for filename, identity in CARDS:
            c = card(filename, identity)
            self.assertEqual(c["config"]["title"], TITLE)
            self.assertEqual(c["name"], TITLE)
            self.assertEqual(c["config"]["metricNote"]["displayName"], TITLE)
            self.assertEqual(c["config"]["metricCode"], "pjm_prog_completion_rate")
            self.assertIsNone(c["config"]["value"])

    def test_cross_month_completion_inside_period_counted_once(self):
        self.rates([node("2026-01-15","2026-02-01",True), node("2026-02-15")], 50)

    def test_completion_from_outside_whole_period_is_included(self):
        self.rates([node("2025-12-10","2026-02-01",True),node("2026-02-15")], 50)

    def test_normal_pending_excluded_and_true_zero_preserved(self):
        self.rates([node("2026-01-15"), node("2026-02-15",pending=True)], 0)

    def test_no_due_nodes_has_no_percentage(self):
        self.rates([node("2026-02-15",pending=True)], None)

    def test_empty_selection_has_no_percentage(self):
        self.rates([], None)

    def test_dates_are_day_boundaries_not_whole_months(self):
        self.rates([node("2026-01-01","2026-01-01",True),node("2026-01-20")],
            0,dateFrom="2026-01-15",dateTo="2026-01-31")

    def test_same_department_project_and_risk_scope(self):
        rows = [node("2026-01-15","2026-01-15",True),
            node("2026-01-15",dept="B",project="P2",risk="LOW")]
        self.rates(rows,100,deptId="A")
        self.rates(rows,0,projectNo="P2")
        self.rates(rows,100,riskLevel="HIGH")
        self.rates(rows,None,deptId="missing")

if __name__ == "__main__":
    unittest.main(argv=[__file__] + remaining)
