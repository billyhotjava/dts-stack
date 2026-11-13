"""Execute delivered PJM card queries against independent full-ledger fixtures."""
import json
import re
import unittest
from pathlib import Path
from test_models import Project, batch
from test_parsers import ROOT, execute, macros

SCREENS = ROOT.parent / "05-applications/pjm/current"
START, END = "2026-06-15", "2026-10-15"

def components(name):
    return json.loads((SCREENS / ("gpmc-" + name + "-v4.json")).read_text())["components"]

def card(name, code=None, identifier=None):
    return next(c for c in components(name)
                if c.get("type") == "number-card"
                and (c["id"] == identifier if identifier else c.get("config", {}).get("metricCode") == code))

def query(component):
    sql = component["dataSource"]["sqlConfig"]["query"]
    sql = re.sub(r"\[\[.*?\]\]", "", sql, flags=re.S)
    return sql.replace("{{dateFrom}}", "'" + START + "'").replace(
        "{{dateTo}}", "'" + END + "'").replace("public.", "").strip().rstrip(";")

def evaluate(component, fixtures):
    sql = query(component)
    project = Project("pjm", fixtures)
    names = re.findall(r"\bbiz_(?:dwd|dws|ads)_[a-z0-9_]+", sql)
    for name in names:
        project.ref(name)
    rows = project.run(names[0], sql)
    field = component.get("config", {}).get("valueField")
    return rows[0][field] if field else next(iter(rows[0].values()))

def ledger(name, rows):
    return {name: batch([dict(project_no="P1", dept="D", **r) for r in rows],
                        "complete", "2026-11-13")}

class ScreenMetricTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        execute(str(macros("pjm").ensure_date_helpers()))

    def test_quality_period_counts_and_global_current_open_stock(self):
        fixtures = ledger("ods_quality_issue_v2", [
            dict(issue_date="2026-01-10", status="未完成归零", issue_category="设计"),
            dict(issue_date="2026-06-10", status="已完成技术归零", issue_category="设计"),
            dict(issue_date="2026-07-10", status="已完成技术归零", issue_category="设计"),
            dict(issue_date="2026-07-20", status="未完成归零", issue_category="工艺"),
            dict(issue_date="2026-10-20", status="未完成归零", issue_category="设计"),
        ])
        for code, want in [("pjm_qual_new_issues", 2), ("pjm_qual_open_issues", 3),
                           ("pjm_qual_zero_rate", 50), ("pjm_qual_top1_count", 2)]:
            with self.subTest(metric=code):
                self.assertEqual(evaluate(card("quality-board", code), fixtures), want)

    def test_risk_period_counts_and_stock_at_end(self):
        fixtures = ledger("ods_risk_info_v2", [
            dict(risk_submit_time="2026-01-10", risk_status="未释放", risk_level="高"),
            dict(risk_submit_time="2026-06-10", risk_status="已释放", risk_level="高"),
            dict(risk_submit_time="2026-07-10", risk_status="未释放", risk_level="中"),
            dict(risk_submit_time="2026-10-20", risk_status="未释放", risk_level="低"),
        ])
        for code, want in [("pjm_risk_total", 1), ("pjm_risk_high", 0), ("pjm_risk_mid", 1),
                           ("pjm_risk_open", 2), ("pjm_risk_release_rate", 0)]:
            with self.subTest(metric=code):
                self.assertEqual(evaluate(card("risk-board", code), fixtures), want)
        for code, want in [("pjm_risk_total", 1), ("pjm_risk_high", 0),
                           ("pjm_risk_mid", 1), ("pjm_risk_low", 0)]:
            with self.subTest(drill=code):
                self.assertEqual(evaluate(card("drill-risk", code), fixtures), want)

    def test_tech_new_period_and_unclosed_stock_at_end(self):
        fixtures = ledger("ods_tech_state_v2", [
            dict(change_submit_time="2026-01-10", change_category="I",
                 completion_signature="否", reform_status="待整改"),
            dict(change_submit_time="2026-06-10", change_category="III",
                 completion_signature="是", reform_status="不涉及"),
            dict(change_submit_time="2026-07-10", change_category="II",
                 completion_signature="否", reform_status="待整改"),
            dict(change_submit_time="2026-10-20", change_category="I",
                 completion_signature="否", reform_status="待整改"),
        ])
        for code, want in [("pjm_tech_total_changes", 1), ("pjm_tech_unsigned_total", 2),
                           ("pjm_tech_signature_rate", 33.33), ("pjm_tech_reform_pending_i_ii", 2),
                           ("pjm_tech_reform_rate", 0)]:
            with self.subTest(metric=code):
                self.assertEqual(evaluate(card("tech-state-board", code), fixtures), want)

    def test_budget_cards_use_latest_snapshot_per_project(self):
        rows = [
            dict(project_no="P1", research_lab="D", snapshot_date="2026-10-01",
                 budget_no="B", budget_amount_adjusted="100", book_cost_amount="50"),
            dict(project_no="P1", research_lab="D", snapshot_date="2026-11-01",
                 budget_no="B", budget_amount_adjusted="120", book_cost_amount="60"),
            dict(project_no="P2", research_lab="D", snapshot_date="2026-09-01",
                 budget_no="B", budget_amount_adjusted="80", book_cost_amount="40"),
        ]
        fixtures = {"ods_budget_v2": batch(rows, "complete", "2026-11-13")}
        for name in ["budget-board", "drill-budget"]:
            with self.subTest(screen=name):
                self.assertEqual(evaluate(card(name, "pjm_budg_total"), fixtures), 200)

    def test_budget_without_denominators_has_no_fabricated_health(self):
        rows = [dict(project_no="P1", research_lab="D", snapshot_date="2026-11-01",
                     budget_no="B", budget_amount_adjusted="0", book_cost_amount="0")]
        fixtures = {"ods_budget_v2": batch(rows, "complete", "2026-11-13")}
        for name in ["budget-board", "drill-budget"]:
            with self.subTest(screen=name):
                self.assertIsNone(evaluate(card(name, "pjm_budg_health_score"), fixtures))
        project = Project("pjm", fixtures)
        self.assertIsNone(project.run("biz_ads_budget_derived_v2")[0]["pjm_budg_health_score"])

    def test_strategic_risk_includes_changed_overdue_and_exact_dates(self):
        fixtures = ledger("ods_project_subject_domain_v2", [
            dict(plan_date="2026-07-10", node_type="里程碑", risk_level="高",
                 completion_status="超期未完成已变更", node_task="in range"),
            dict(plan_date="2026-06-10", node_type="里程碑", risk_level="高",
                 completion_status="超期未完成未变更", node_task="before date from"),
        ])
        self.assertEqual(evaluate(card("strategic-overview", "pjm_risk_warning_index"), fixtures), 6)

    def test_multi_column_cards_bind_the_intended_field(self):
        bindings = {
            "strategic-overview": {"gpmc-overview-kpi-active": "进行中项目",
                                  "gpmc-overview-kpi-delay": "延期项目",
                                  "gpmc-overview-kpi-risk": "风险预警指数",
                                  "gpmc-overview-gauge-quality": "质量健康分"},
            "drill-quality": {"drill-quality-kpi-2": "现存率", "drill-quality-kpi-3": "计划提交率",
                              "drill-quality-kpi-4": "质量健康度"},
            "drill-risk": {"drill-risk-kpi-2": "高风险", "drill-risk-kpi-3": "中风险",
                           "drill-risk-kpi-4": "低风险"},
            "drill-tech-state": {"drill-tech-kpi-2": "整改完成率", "drill-tech-kpi-3": "未签署比率"},
        }
        for name, mapping in bindings.items():
            for identifier, field in mapping.items():
                with self.subTest(component=identifier):
                    c = next(c for c in components(name) if c["id"] == identifier)
                    self.assertEqual(c.get("config", {}).get("valueField"), field)

if __name__ == "__main__":
    unittest.main()
