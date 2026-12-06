"""Full-ledger reload, amount-unit and business-key regression cases."""
from datetime import date
from pathlib import Path
import ast
import csv
import json
import re
import unittest
from jinja2 import Environment, StrictUndefined
from test_parsers import ROOT, execute, literal, macros

class Project:
    def __init__(self, domain, fixtures):
        self.folder = ROOT / domain / "dbt"
        self.models = {p.stem: p for p in (self.folder / "models").rglob("*.sql")}
        self.fixtures = fixtures
        self.ctes = {}
        self.env = Environment(undefined=StrictUndefined, keep_trailing_newline=True,
                               extensions=["jinja2.ext.do"])
        self.env.globals.update(config=lambda **kw: "", ref=self.ref)
        definitions = "\n".join(p.read_text() for p in sorted((self.folder / "macros").glob("*.sql"))
                                if p.stem != "dts_schema_only")
        module = self.env.from_string(definitions).module
        self.context = {name: getattr(module, name) for name in dir(module) if not name.startswith("_")}

    def fixture(self, name):
        columns = ast.literal_eval(re.search(
            r"dts_columns=(\[.*?\]), dts_primary_keys", self.models[name].read_text()).group(1))
        rows = self.fixtures.get(name, [])
        names = ",".join('"' + c["name"] + '"' for c in columns)
        if not rows:
            return "SELECT " + ",".join("NULL::" + c["data_type"] + ' AS "' + c["name"] + '"'
                                      for c in columns) + " WHERE false"
        values = []
        for i, row in enumerate(rows, 1):
            row = dict(id=i, **row)
            values.append("(" + ",".join(literal(row.get(c["name"])) + "::" + c["data_type"]
                                        for c in columns) + ")")
        return "SELECT * FROM (VALUES " + ",".join(values) + ") input(" + names + ")"

    def ref(self, name):
        if name not in self.ctes:
            if name.startswith("ods_"):
                code = self.fixture(name)
            else:
                code = self.env.from_string(self.models[name].read_text()).render(**self.context)
            self.ctes[name] = code.strip().rstrip(";")
        return '"' + name + '"'

    def run(self, name, tail=None):
        self.ref(name)
        sql = "WITH " + ",".join('"' + n + '" AS (' + s + ")" for n, s in self.ctes.items())
        sql += " SELECT coalesce(jsonb_agg(to_jsonb(result)), '[]'::jsonb) FROM ("
        sql += tail or 'SELECT * FROM "' + name + '"'
        return execute(sql + ") result;")[0]

def batch(rows, key, time, task="ledger"):
    return [dict(row, _dts_batch_id=key, _dts_import_time=time, _dts_task_id=task) for row in rows]

class FullSnapshotTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        execute(str(macros("pjm").ensure_date_helpers()))

    def test_pjm_all_ten_ledgers_replace_only_their_own_scope(self):
        scopes = {
            "budget": ("ods_budget_v2", ["project_no", "research_lab", "snapshot_date"],
                       dict(snapshot_date="2026-11-01", budget_no="B")),
            "material_info": ("ods_material_info_v2", ["project_no", "dept_owner"], {}),
            "progress_measure": ("ods_progress_measure_v2", ["project_no"], {}),
            "project_subject_domain": ("ods_project_subject_domain_v2", ["project_no", "dept"], {}),
            "quality_issue": ("ods_quality_issue_v2", ["project_no", "dept"], {}),
            "quality_measure": ("ods_quality_measure_v2", ["project_no", "dept"], {}),
            "risk_info": ("ods_risk_info_v2", ["project_no", "dept"], {}),
            "risk_measure": ("ods_risk_measure_v2", ["project_no", "dept"], {}),
            "tech_state_measure": ("ods_tech_state_measure_v2", ["project_no", "dept"], {}),
            "tech_state": ("ods_tech_state_v2", ["project_no", "dept"], {}),
        }
        for stem, (ods, scope, extra) in scopes.items():
            with self.subTest(ledger=stem):
                first = dict({k: "P1" if k == "project_no" else "D1" for k in scope}, **extra)
                other = dict(first, project_no="P2")
                rows = batch([first, first], "old", "2026-11-01") + batch(
                    [first], "new", "2026-11-02") + batch([other], "other", "2026-10-01")
                name = "stg_pm__" + stem + "_v2"
                result = Project("pjm", {ods: rows}).run(name)
                self.assertEqual(len(result), 2, stem)

    def test_finance_all_ledgers_replace_complete_project_or_department(self):
        fields = {
            "budget": dict(project_no="P1", dept_name="D", budget_no="B", total_budget="100"),
            "research_fund": dict(project_model="P1", dept_name="D", total_fund="100"),
            "contract_balance": dict(subject_code="1123", dept_name="D", balance="100"),
            "aux_balance_personal": dict(subject_code="1221", employee_dept="D", balance="100"),
            "research_contract": dict(contract_year="2026", contract_no="C", resp_unit="D", contract_amount="100"),
        }
        for name, first in fields.items():
            with self.subTest(ledger=name):
                other = dict(first)
                for key in ["project_no", "project_model", "dept_name", "employee_dept", "resp_unit"]:
                    if key in other:
                        other[key] = "OTHER"
                rows = batch([first, first], "old", "2026-11-01") + batch(
                    [first], "new", "2026-11-02") + batch([other], "other", "2026-10-01")
                result = Project("finance", {"ods_finance_" + name: rows}).run("stg_fin__" + name)
                self.assertEqual(len(result), 2, name)

    def test_equipment_complete_file_removes_missing_device_without_touching_other_task(self):
        first = dict(device_no="DEVICE-A", resp_unit="D")
        removed = dict(device_no="DEVICE-B", parent_device_no="DEVICE-A", resp_unit="D")
        rows = batch([first, removed], "old", "2026-11-01", "TASK-A") + batch(
            [first], "new", "2026-11-02", "TASK-A") + batch(
            [dict(device_no="OTHER", resp_unit="D")], "other", "2026-10-01", "TASK-B")
        result = Project("eqp", {"ods_eqp_project_info": rows}).run("stg_eqp__project_info")
        self.assertEqual({r["task_no"] for r in result}, {"DEVICE-A", "OTHER"})
        self.assertEqual(len(result), 2)

    def test_equipment_parent_tree_stays_unique_after_reload(self):
        once = [dict(device_no="R", resp_unit="D"),
                dict(device_no="C", parent_device_no="R", resp_unit="D"),
                dict(device_no="L", parent_device_no="C", resp_unit="D")]
        rows = batch(once, "old", "2026-11-01") + batch(once, "new", "2026-11-02")
        result = Project("eqp", {"ods_eqp_project_info": rows}).run("stg_eqp__project_info")
        self.assertEqual(len(result), 3)
        self.assertEqual({r["task_no"]: r["level_no"] for r in result}, {"R": 1, "C": 2, "L": 3})

    def test_patent_missing_numbers_and_placeholders_survive_within_latest_snapshot(self):
        a = dict(patent_name="A", department_name="D", patent_no="-", application_date="2026-01-01")
        b = dict(patent_name="B", department_name="D", patent_no="", application_date="2026-01-02")
        c = dict(patent_name="C", department_name="D", patent_no="-", application_date="2026-01-03")
        rows = batch([a, b, c], "old", "2026-11-01") + batch([a, b, c], "new", "2026-11-02")
        result = Project("patent", {"ods_patent_register": rows}).run("biz_dwd_patent_register")
        self.assertEqual(len(result), 3)
        self.assertEqual({r["patent_name"] for r in result}, {"A", "B", "C"})
        self.assertTrue(all(r["patent_no"] is None for r in result))

class AmountAndStateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        execute(str(macros("pjm").ensure_date_helpers()))

    def test_pjm_budget_id_includes_project(self):
        rows = [dict(project_no=p, budget_no="SAME", research_lab="D",
                     snapshot_date="2026-11-01", budget_amount_adjusted="100") for p in ["P1", "P2"]]
        result = Project("pjm", {"ods_budget_v2": batch(rows, "one", "2026-11-02")}).run("biz_dwd_budget_v2")
        self.assertEqual(len({r["budget_id"] for r in result}), 2)

    def test_amount_units_are_applied_at_actual_staging_calls(self):
        examples = [
            ("pjm", "ods_budget_v2", "stg_pm__budget_v2",
             dict(project_no="P", budget_no="B", snapshot_date="2026-11-01",
                  budget_amount_adjusted="5000元"), "budget_amount", .5),
            ("finance", "ods_finance_research_fund", "stg_fin__research_fund",
             dict(project_model="P", total_fund="1.2亿"), "total_fund", 12000),
            ("finance", "ods_finance_contract_balance", "stg_fin__contract_balance",
             dict(subject_code="1123", balance="2万元"), "balance", 20000),
            ("eqp", "ods_eqp_project_info", "stg_eqp__project_info",
             dict(device_no="E", contract_amount="1.2亿"), "contract_amount", 12000),
        ]
        for domain, ods, name, row, field, expected in examples:
            with self.subTest(model=name):
                result = Project(domain, {ods: batch([row], "one", "2026-11-02")}).run(name)
                self.assertEqual(result[0][field], expected)

    def test_invalid_balance_is_not_settled_or_zero_direction(self):
        rows = batch([dict(subject_code="1221", balance="invalid", employee_dept="D")],
                     "one", "2026-11-02")
        result = Project("finance", {"ods_finance_aux_balance_personal": rows}).run("biz_dwd_aux_balance_personal")[0]
        self.assertIsNone(result["balance"])
        self.assertNotEqual(result["attention_code"], "SETTLED")
        self.assertNotEqual(result["balance_direction"], "zero")

    def test_excel_summary_rows_are_not_budget_facts(self):
        rows = batch([dict(project_no="P", total_budget="100"),
                      dict(project_no="合计", total_budget="100"),
                      dict(project_no="总计", total_budget="100"),
                      dict(project_no="小计", total_budget="100")], "one", "2026-11-02")
        result = Project("finance", {"ods_finance_budget": rows}).run("biz_dwd_budget")
        self.assertEqual(len(result), 1)

    def test_unknown_signature_text_is_not_submitted_requirement(self):
        rows = batch([dict(project_no="P", dept="D", tech_state_name="change",
                           change_category="I", change_submit_time="2026-11-01",
                           file_signature_status="待定")], "one", "2026-11-02")
        result = Project("pjm", {"ods_tech_state_v2": rows}).run("biz_dws_tech_state_monthly_v2")
        self.assertEqual(result[0]["requirement_submitted_cnt"], 0)

    def test_budget_current_snapshot_is_chosen_per_project_and_lab(self):
        rows = [dict(project_no="P1", research_lab="D", budget_no="B", snapshot_date="2026-10-31", budget_amount_adjusted="100"),
                dict(project_no="P1", research_lab="D", budget_no="B", snapshot_date="2026-11-30", budget_amount_adjusted="110"),
                dict(project_no="P2", research_lab="D", budget_no="B", snapshot_date="2026-11-01", budget_amount_adjusted="200")]
        result = Project("pjm", {"ods_budget_v2": batch(rows, "one", "2026-11-02")}).run("biz_dwd_budget_v2")
        current = [r for r in result if r.get("is_latest_snapshot")]
        self.assertEqual(sum(r["budget_amount"] for r in current), 310)
        self.assertEqual(len(result), 3, "business snapshot history must remain queryable")

    def test_quality_age_uses_current_business_date(self):
        rows = batch([dict(project_no="P", dept="D", issue_name="open",
                           issue_date="2026-01-01", last_update_time="2026-01-02")],
                     "one", "2026-11-02")
        result = Project("pjm", {"ods_quality_issue_v2": rows}).run("biz_dwd_quality_issue_v2")[0]
        expected = execute("SELECT json_build_object('days', current_date - date '2026-01-01');")[0]["days"]
        self.assertEqual(result["pending_days"], expected)

    def test_material_overdue_is_not_frozen_at_last_update(self):
        rows = batch([dict(project_no="P", pbs_no="PBS", dept_owner="D",
                           contract_delivery_date="2026-04-01", last_update_time="2026-03-01")],
                     "one", "2026-11-02")
        result = Project("pjm", {"ods_material_info_v2": rows}).run("biz_dwd_material_delivery_v2")[0]
        self.assertTrue(result["is_overdue_undelivered"])

    def test_project_overrun_offsets_unused_budget_within_the_project(self):
        rows = [dict(project_no="P", dept_name="D", budget_no="B1", total_budget="100", book_cost="50"),
                dict(project_no="P", dept_name="D", budget_no="B2", total_budget="100", book_cost="170")]
        project = Project("finance", {"ods_finance_budget": batch(rows, "one", "2026-11-13")})
        row = project.run("biz_dws_budget_by_project")[0]
        self.assertEqual(row["total_budget"], 200)
        self.assertEqual(row["book_cost"], 220)
        self.assertEqual(row["overrun_amount"], 20)

    def test_composite_keeps_month_with_quality_but_no_progress_nodes(self):
        rows = batch([dict(project_no="P", dept="D", issue_name="quality-only",
                           issue_date="2026-07-10", status="未完成归零")], "one", "2026-11-13")
        result = Project("pjm", {"ods_quality_issue_v2": rows}).run("biz_ads_composite_derived_v2")
        self.assertEqual([row["period_month"] for row in result], ["2026-07"])
        self.assertIsNone(result[0]["pjm_composite_health"])
        self.assertIsNone(result[0]["health_warning_level"])

    def test_registered_progress_percentages_use_percent_fields(self):
        rows = [dict(project_no="P", dept="D", node_task=str(i), node_type="里程碑",
                     plan_date="2026-07-10", completion_status=status, actual_date=actual)
                for i, (status, actual) in enumerate([
                    ("按时完成", "2026-07-10"), ("超期已完成未变更", "2026-07-12"),
                    ("超期未完成未变更", None), ("正常待完成", None)])]
        result = Project("pjm", {"ods_project_subject_domain_v2":
            batch(rows, "one", "2026-11-13")}).run("biz_ads_progress_derived_v2")[0]
        registry = json.loads((ROOT / "pjm/dbt/docs/metric-registry.json").read_text())["metrics"]
        for code, expected in [("pjm_prog_completion_rate", 66.67),
                               ("pjm_prog_overdue_completion_rate", 25),
                               ("pjm_prog_milestone_completion_rate", 66.67)]:
            with self.subTest(metric=code):
                self.assertEqual(result[code], expected)
                self.assertEqual(registry[code]["dbtField"], "biz_ads_progress_derived_v2." + code)

    def test_contract_balances_classify_by_subject_first_digit(self):
        rows = [dict(subject_code=code, dept_name="D", contract_name="C"+code, balance="100")
                for code in ["112301", "1214.01", "220201", "2302.01", "5001.01"]]
        result = Project("finance", {"ods_finance_contract_balance":
            batch(rows, "one", "2026-11-13")}).run("biz_dwd_contract_balance")
        self.assertEqual({r["subject_code"]: (r["balance_type_code"], r["balance_type_label"]) for r in result},
                         {"112301": ("PREPAID", "预付"),
                          "1214.01": ("PREPAID", "预付"),
                          "220201": ("PAYABLE", "应付"),
                          "2302.01": ("PAYABLE", "应付"),
                          "5001.01": ("OTHER", "其他")})

    def test_personal_balances_classify_by_subject_first_digit(self):
        rows = [
            dict(subject_code="1122.01", subject_name="其他应收-备用金", employee_dept="D", employee_name="A", balance="12500"),
            dict(subject_code="1218.01", subject_name="其他应收款-借款", employee_dept="D", employee_name="B", balance="25000"),
            dict(subject_code="2211.01", subject_name="应付职工薪酬-工资", employee_dept="D", employee_name="C", balance="-12800"),
            dict(subject_code="2201.01", subject_name="应付职工薪酬-多付", employee_dept="D", employee_name="E", balance="1500"),
            dict(subject_code="5001.01", subject_name="研发支出-其他", employee_dept="D", employee_name="F", balance="500"),
        ]
        result = Project("finance", {"ods_finance_aux_balance_personal":
            batch(rows, "one", "2026-11-13")}).run("biz_dwd_aux_balance_personal")
        self.assertEqual(
            {r["subject_code"]: (r["subject_code_prefix"], r["subject_category_code"], r["attention_code"]) for r in result},
            {
                "1122.01": ("1", "RECEIVABLE_LOAN", "OUTSTANDING"),
                "1218.01": ("1", "RECEIVABLE_LOAN", "LARGE_LOAN"),
                "2211.01": ("2", "PAYROLL_PAYABLE", "CREDIT"),
                "2201.01": ("2", "PAYROLL_PAYABLE", "DEBIT_REVIEW"),
                "5001.01": ("5", "OTHER", "DEBIT_REVIEW"),
            },
        )

    def test_research_fund_screen_keeps_model_wanyuan_unit(self):
        screen = ROOT.parent / "05-applications/finance/current/s10-fin-research-fund.json"
        card = next(c for c in json.loads(screen.read_text())["components"]
                    if "SUM(d.total_fund)" in c.get("dataSource", {}).get("sqlConfig", {}).get("query", ""))
        query = re.sub(r"\[\[.*?\]\]", "", card["dataSource"]["sqlConfig"]["query"], flags=re.S)
        query = query.replace("public.biz_ads_research_fund_status", '"biz_ads_research_fund_status"')
        row = dict(project_model="P", dept_name="D", total_fund="100", cycle="2026.01-2027.12")
        project = Project("finance", {"ods_finance_research_fund": batch([row], "one", "2026-11-02")})
        result = project.run("biz_ads_research_fund_status", query)
        self.assertEqual(result[0]["value"], 100)

    def test_research_fund_counts_each_record_once_with_department_filters(self):
        screen = ROOT.parent / "05-applications/finance/current/s10-fin-research-fund.json"
        queries = {c["id"]: c["dataSource"]["sqlConfig"]["query"]
                   for c in json.loads(screen.read_text())["components"]
                   if c.get("dataSource", {}).get("sqlConfig", {}).get("query")}
        model = "biz_ads_research_fund_status"
        department_model = "biz_ads_research_fund_department"
        year = date.today().year
        record = dict(project_model="P1", channel="渠道甲", total_fund="100", cycle=f"{year - 1}.01-{year + 1}.12")
        rows = batch([dict(record, dept_name="已移除科室")], "old", "2026-11-01") + batch([
            dict(record, dept_name="科室A"),
            dict(record, dept_name="科室B"),
            dict(record, dept_name="科室B、 科室C\n科室A"),
            dict(record, dept_name=None, channel="渠道乙"),
            dict(record, dept_name="科室A组", project_model="P2"),
        ], "new", "2026-11-02")

        def query_screen(component_id, dept=None):
            def bind_optional(match):
                clause = match.group(1)
                if dept is not None and "{{filterDept}}" in clause:
                    return clause.replace("{{filterDept}}", literal(dept))
                return ""

            query = re.sub(r"\[\[(.*?)\]\]", bind_optional, queries[component_id], flags=re.S)
            project = Project("finance", {"ods_finance_research_fund": rows})
            for dependency in (model, department_model):
                if f"public.{dependency}" in query:
                    project.ref(dependency)
                    query = query.replace(f"public.{dependency}", f'"{dependency}"')
            return project.run(model, query)

        self.assertEqual({r["value"] for r in query_screen("fr-filter-filterDept")},
                         {"科室A", "科室B", "科室C", "科室A组"})
        for dept, total in [(None, 300), ("科室A", 100), ("科室B", 100), ("科室C", 100),
                            ("科室A组", 100), ("已移除科室", 0), ("科室", 0)]:
            with self.subTest(dept=dept):
                self.assertEqual(query_screen("fr-kpi-total", dept)[0]["value"], total)

        result = Project("finance", {"ods_finance_research_fund": rows}).run(model)
        self.assertEqual(len(result), 3)
        self.assertEqual({r["project_model"]: r["dept_name"] for r in result if r["channel"] == "渠道甲"},
                         {"P1": "科室A、科室B、科室C", "P2": "科室A组"})
        departments = Project("finance", {"ods_finance_research_fund": rows}).run(department_model)
        self.assertEqual(len(departments), 4)
        self.assertEqual({r["dept_name"] for r in departments}, {"科室A", "科室B", "科室C", "科室A组"})
        detail = query_screen("fr-active-table", "科室B")
        self.assertEqual([(r["项目型号"], r["研究室"]) for r in detail], [("P1", "科室A、科室B、科室C")])
        summary = Project("finance", {"ods_finance_research_fund": rows}).run("biz_dws_research_fund_by_channel")
        self.assertEqual(sum(r["project_count"] for r in summary), 3)
        self.assertEqual(sum(r["total_fund"] for r in summary), 300)

        # Verify screen year filter binds filterDept and cascades reset on department changes.
        screen_doc = json.loads(screen.read_text())
        year_filter = next(c for c in screen_doc["components"] if c["id"] == "fr-filter-filterYear")
        self.assertEqual(year_filter["dataSource"]["sqlConfig"]["parameterBindings"],
                         [{"name": "filterDept", "variableKey": "filterDept"}])
        year_var = next(v for v in screen_doc["globalVariables"] if v["key"] == "filterYear")
        self.assertEqual(year_var.get("dependsOn"), "filterDept")

        # Verify biz_ads_research_fund_department derives from materialized biz_dwd_research_fund (no STG/ODS drift).
        dept_sql = (ROOT / "finance/dbt/models/ads/biz_ads_research_fund_department.sql").read_text()
        self.assertIn("ref('biz_dwd_research_fund')", dept_sql)
        self.assertNotIn("stg_fin__research_fund", dept_sql)

    def test_research_fund_deduplicates_after_cleaning_formatting_differences(self):
        year = date.today().year
        rows = batch([
            dict(project_model="P1", channel="渠道甲", dept_name=None, client_unit="甲方A",
                 cycle=f"{year - 1}.01-{year + 1}.12", cycle_start="", total_fund="100",
                 received_fund="50", arrears_fund="0", total_spent="40", is_major_project="是"),
            dict(project_model="P1 ", channel="渠道甲", dept_name="科室B", client_unit="甲方A ",
                 cycle=f"{year - 1}.01-{year + 1}.12 ", cycle_start=None, total_fund="100.00",
                 received_fund="50万元", arrears_fund="0.0", total_spent="40.00", is_major_project="重大"),
            dict(project_model="P1", channel="渠道甲", dept_name="科室A", client_unit="甲方A",
                 cycle=f"{year - 1}.01-{year + 1}.12", cycle_start="-", total_fund="1,000,000元",
                 received_fund="50.0", arrears_fund="-0", total_spent="40", is_major_project="true"),
        ], "fmt", "2026-12-06")
        project = Project("finance", {"ods_finance_research_fund": rows})
        facts = project.run("biz_ads_research_fund_status")
        self.assertEqual(len(facts), 1)
        self.assertEqual(facts[0]["total_fund"], 100)
        self.assertEqual(facts[0]["dept_name"], "科室A、科室B")
        depts = project.run("biz_ads_research_fund_department")
        self.assertEqual({r["dept_name"] for r in depts}, {"科室A", "科室B"})
        self.assertEqual({r["research_fund_id"] for r in depts}, {facts[0]["research_fund_id"]})

if __name__ == "__main__":
    unittest.main()
