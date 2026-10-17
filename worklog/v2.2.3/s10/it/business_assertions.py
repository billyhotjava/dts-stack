"""Independent CSV oracles for selected PJM and finance business results."""
from __future__ import annotations

import calendar
import csv
import re
from collections import Counter, defaultdict
from datetime import date, timedelta
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

from psycopg2 import sql


def read_rows(root: Path, table: str) -> list[dict]:
    paths = list(root.rglob(table + ".csv"))
    assert len(paths) == 1, "ambiguous fixture: " + table
    with paths[0].open(encoding="utf-8-sig", newline="") as stream:
        return list(csv.DictReader(stream))


def amount(value: str) -> Decimal:
    return Decimal(value.replace(",", "")) if value else Decimal(0)


def fixture_date(value: str) -> date | None:
    value = value.strip()
    if not value or value in ("/", "-", "—", "无"):
        return None
    if re.fullmatch(r"\d+(?:\.\d+)?", value):
        return date(1899, 12, 30) + timedelta(days=int(Decimal(value)))
    parts = re.fullmatch(r"(\d{4})[年/.-](\d{1,2})(?:[月/.-](\d{1,2}))?[日月]?", value)
    assert parts, "unsupported QA fixture date: " + value
    year, month = int(parts[1]), int(parts[2])
    return date(year, month, int(parts[3]) if parts[3] else calendar.monthrange(year, month)[1])


def verify_business(connection, root: Path, package: str, schema: str) -> dict:
    """Compare database output to source rows, without reading model SQL or downstream totals."""
    assertions = 0
    evidence = {}

    def equal(actual, expected, label):
        nonlocal assertions
        assert actual == expected, f"{label}: expected {expected!r}, actual {actual!r}"
        assertions += 1

    def table(name):
        with connection.cursor() as cursor:
            cursor.execute(sql.SQL("select * from {}.{}").format(sql.Identifier(schema), sql.Identifier(name)))
            fields = [column.name for column in cursor.description]
            return [dict(zip(fields, row)) for row in cursor.fetchall()]

    def rate(numerator, denominator, places="0.01"):
        return (numerator * 100 / denominator).quantize(Decimal(places), rounding=ROUND_HALF_UP) if denominator else Decimal(0)

    if package == "finance":
        funds = read_rows(root, "ods_finance_own_fund")
        categories = {"事业基金": "PUBLIC_INSTITUTION_FUND", "职工福利基金": "EMPLOYEE_WELFARE_FUND", "安全生产基金": "SAFETY_PRODUCTION_FUND"}
        grouped = defaultdict(lambda: defaultdict(Decimal))
        for row in funds:
            for category in (categories[row["fund_category"]], "ALL"):
                grouped[(int(row["year_num"]), category)][row["fund_source"]] += amount(row["amount"])
        outputs = table("biz_ads_own_fund_kpi")
        equal(len(outputs), len(grouped), "fund year/category grain")
        for row in outputs:
            expected = grouped[(row["year_num"], row["fund_category_code"])]
            opening, increase, usage = (expected[key] for key in ("年初", "预计增加", "预计使用"))
            for field, value in {"opening_amount": opening, "increase_amount": increase, "usage_amount": usage,
                                 "year_end_balance": opening + increase - usage,
                                 "usage_rate": rate(usage, opening + increase)}.items():
                equal(row[field], value, f"fund {row['year_num']}/{row['fund_category_code']} {field}")
        evidence["annualFundGroups"] = len(outputs)

        projects = read_rows(root, "ods_finance_project_fund")
        for output in table("biz_ads_project_fund_kpi"):
            if output["summary_scope"] == "all_projects":
                selected = projects
            elif output["summary_scope"] == "by_major":
                selected = [r for r in projects if (r["is_major_project"] == "true") == (output["scope_key"] == "major")]
            else:
                continue  # Status classification is covered by the package's enum tests, not this amount oracle.
            totals = {field: sum((amount(r[field]) for r in selected), Decimal(0)) for field in
                      ("total_fund", "direct_ctrl", "reserve_indirect", "direct_spent", "indirect_spent", "received_fund", "receivable_fund")}
            equal(output["project_count"], len({r["project_id"] for r in selected}), "project distinct count")
            equal(output["record_count"], len(selected), "project record count")
            for field, value in totals.items():
                equal(output["sum_" + field], value, "project " + output["scope_key"] + " " + field)
            equal(output["sum_total_spent"], totals["direct_spent"] + totals["indirect_spent"], "project spent")
            balances = [amount(r["total_fund"]) - amount(r["direct_spent"]) - amount(r["indirect_spent"]) for r in selected]
            equal(output["sum_remaining_fund"], sum(max(v, 0) for v in balances), "positive project balance")
            equal(output["sum_overspend_amount"], sum(max(-v, 0) for v in balances), "project overspend")
            equal(output["overall_received_rate"], rate(totals["received_fund"], totals["total_fund"]), "project received ratio")
        evidence["projectFundRecords"] = len(projects)

        for fixture, model, personal in [("ods_finance_aux_balance", "biz_ads_aux_balance_kpi", False),
                                         ("ods_finance_aux_balance_personal", "biz_ads_aux_balance_personal_kpi", True)]:
            rows = read_rows(root, fixture)
            balances = [amount(r["balance"]) for r in rows]
            output = table(model)
            equal(len(output), 1, model + " aggregate grain")
            expected = {"record_count": len(rows), "subject_count": len({r["subject_code"] for r in rows}),
                        "net_balance" if personal else "total_balance": sum(balances)}
            if personal:
                expected.update(debit_total=sum(v for v in balances if v > 0), credit_total=sum(-v for v in balances if v < 0),
                                employee_count=len({r["employee_name"] for r in rows}))
            else:
                expected.update(total_abs_balance=sum(abs(v) for v in balances), contract_count=len({r["contract_name"].strip() for r in rows if r["contract_name"].strip() not in ("", "—", "-", "/")}))
            for field, value in expected.items():
                equal(output[0][field], value, model + " " + field)
            evidence[model] = {field: str(output[0][field]) for field in expected}
    else:
        if package != "eqp":
            budget = read_rows(root, "ods_budget_v2")
            groups = defaultdict(list)
            for row in budget:
                groups[fixture_date(row["snapshot_date"])].append(row)
            outputs = table("biz_ads_budget_kpi_v2")
            equal(len(outputs), len(groups), "budget snapshot grain")
            for output in outputs:
                rows = groups[output["snapshot_date"]]
                totals = {field: sum((amount(r[source]) for r in rows), Decimal(0)) for field, source in
                          [("total_budget", "budget_amount_adjusted"), ("total_prepaid", "prepaid_amount"),
                           ("total_book_cost", "book_cost_amount"), ("total_payable", "payable_amount")]}
                executed = totals["total_prepaid"] + totals["total_book_cost"] + totals["total_payable"]
                overrun = [max(Decimal(0), amount(r["prepaid_amount"]) + amount(r["book_cost_amount"]) + amount(r["payable_amount"]) - amount(r["budget_amount_adjusted"])) for r in rows]
                totals.update(item_cnt=len(rows), total_executed=executed, total_remaining=totals["total_budget"] - executed,
                              overrun_amount=sum(overrun), overrun_item_cnt=sum(v > 0 for v in overrun))
                for field, value in totals.items():
                    equal(output[field], value, "budget " + field)
                evidence["budget"] = {field: str(value) for field, value in totals.items()}

            progress = read_rows(root, "ods_project_subject_domain_v2")
            monthly = Counter(fixture_date(r["plan_date"]).strftime("%Y-%m") for r in progress)
            observed = {r["plan_month"]: r["total_cnt"] for r in table("biz_ads_progress_kpi_v2") if r["total_cnt"]}
            equal(observed, dict(monthly), "monthly planned node count")
            evidence["plannedNodesByMonth"] = dict(monthly)

        if package != "pjm-separated":
            tasks = {r["device_no"]: r for r in read_rows(root, "ods_eqp_project_info")}
            children = {key: [r["device_no"] for r in tasks.values() if r["parent_device_no"] == key] for key in tasks}
            money_fields = ["approved_amount", "contract_amount", "paid_amount", "unpaid_amount", "deduction_amount"]

            def rolled(key, field):
                values = [rolled(child, field) for child in children[key]]
                supplied = [v for v in values if v is not None]
                if supplied:
                    return sum(supplied)
                row = tasks[key]
                if row[field]:
                    return amount(row[field])
                # eqp-screen-metric-rules.md §3: derive unpaid before rolling up, without deducting penalties.
                if field == "unpaid_amount" and row["contract_amount"]:
                    return amount(row["contract_amount"]) - amount(row["paid_amount"])
                return None

            outputs = table("biz_dws_eqp_task_rollup")
            equal(len(outputs), len(tasks), "equipment task grain")
            for row in outputs:
                for field in money_fields:
                    equal(row[field], rolled(row["task_no"], field), "equipment " + row["task_no"] + " " + field)
            kpi = next(r for r in table("biz_ads_eqp_kpi") if r["scope_code"] == "ALL")
            equal(kpi["task_cnt"], sum(not v for v in children.values()), "equipment leaves counted once")
            for field in money_fields:
                expected = sum((rolled(key, field) or Decimal(0) for key, row in tasks.items() if not row["parent_device_no"]), Decimal(0))
                equal(kpi[field], expected, "equipment ALL " + field)
            evidence["equipmentAmounts"] = {field: str(kpi[field]) for field in money_fields}

            imported = {(r["device_no"], r["node_name"]): r for r in read_rows(root, "ods_eqp_node_plan_import")}
            nodes = table("biz_dwd_eqp_milestone")
            equal(len(nodes), len(tasks) * 7, "seven standard nodes per equipment task")
            with connection.cursor() as cursor:
                cursor.execute("select current_date")
                as_of = cursor.fetchone()[0]
            for row in nodes:
                source = imported.get((row["task_no"], row["milestone_label"]), {})
                planned, actual = fixture_date(source.get("plan_finish_date", "")), fixture_date(source.get("actual_finish_date", ""))
                equal(row["plan_finish_date"], planned, "node planned date")
                equal(row["actual_finish_date"], actual, "node actual date")
                status = ("DATA_ERROR" if actual else "NOT_REQUIRED") if not planned else (
                    ("DONE_ON_TIME" if actual <= planned else "DONE_LATE") if actual else
                    "OVERDUE" if planned < as_of else "DUE_SOON" if planned <= as_of + timedelta(days=30) else "PENDING")
                equal(row["status_code"], status, "node " + row["task_no"] + "/" + row["milestone_label"])
            evidence["equipmentNodes"] = {"asOfDate": str(as_of), "standardNodes": len(nodes), "statuses": dict(Counter(r["status_code"] for r in nodes))}
    return {"status": "PASS", "assertions": assertions, "evidence": evidence,
            "coverage": "Selected CSV-based monetary totals, grains and equipment dates/statuses; not exhaustive validation of all 93 PJM metrics or customer-approved business rules"}
