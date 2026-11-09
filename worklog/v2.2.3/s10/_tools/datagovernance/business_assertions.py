"""Independent CSV oracles for selected PJM and finance business results."""
from __future__ import annotations

# Runs inside the isolated QA container with only the tools directory mounted (no repository root, so no
# asset_paths import): standard library plus psycopg2.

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


def cycle_bound(row: dict, at_end: bool) -> date:
    """Finance cycle bound: the separate start/end column, else one side of the 研制周期 range text."""
    value = (row.get("cycle_end" if at_end else "cycle_start") or "").strip()
    if not value:
        parts = re.split(r"\s*(?:至|到|~|～|—|–|-(?=\d{4}))\s*", row["cycle"].strip())
        assert len(parts) == 2, "unsupported QA cycle: " + row["cycle"]
        value = parts[1 if at_end else 0]
    found = re.fullmatch(r"(\d{4})[年/.-](\d{1,2})(?:[月/.-](\d{1,2}))?[日月]?", value)
    assert found, "unsupported QA cycle bound: " + value
    year, month = int(found[1]), int(found[2])
    day = int(found[3]) if found[3] else (calendar.monthrange(year, month)[1] if at_end else 1)
    return date(year, month, day)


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
        with connection.cursor() as cursor:
            cursor.execute("select current_date")
            as_of = cursor.fetchone()[0]

        def major(value):
            return value.strip() in ("是", "true", "1", "重大", "重大项目")

        budget = read_rows(root, "ods_finance_budget")
        projects = defaultdict(list)
        for row in budget:
            projects[row["project_no"]].append(row)
        progress = {r["project_no"]: r for r in table("biz_ads_budget_project_progress")}
        equal(len(progress), len(projects), "budget project grain")
        for project, rows in projects.items():
            total = sum((amount(r["total_budget"]) for r in rows), Decimal(0))
            cost = sum((amount(r["book_cost"]) for r in rows), Decimal(0))
            starts = [cycle_bound(r, False) for r in rows]
            ends = [cycle_bound(r, True) for r in rows]
            start, finish = min(starts), max(ends)
            output = progress[project]
            equal(output["total_budget"], total, project + " total budget")
            equal(output["book_cost"], cost, project + " book cost")
            equal(output["execution_rate"], rate(cost, total), project + " execution rate")
            equal(output["is_major_project"], any(major(r["is_major_project"]) for r in rows), project + " major flag")
            equal((output["cycle_start_date"], output["cycle_end_date"]), (start, finish), project + " cycle")
            elapsed = min(Decimal(100), max(Decimal(0), Decimal((as_of - start).days) * 100 / Decimal((finish - start).days)))
            equal(output["time_progress_rate"], elapsed.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP), project + " time progress")
        evidence["budget"] = {"projects": len(projects), "lines": len(budget), "asOfDate": str(as_of),
                              "totalBudget": str(sum(amount(r["total_budget"]) for r in budget))}

        funds = read_rows(root, "ods_finance_research_fund")
        status = {r["project_model"]: r for r in table("biz_ads_research_fund_status")}
        equal(len(status), len(funds), "research fund grain")
        phases = Counter()
        for row in funds:
            total, spent, received = amount(row["total_fund"]), amount(row["total_spent"]), amount(row["received_fund"])
            start, finish = cycle_bound(row, False), cycle_bound(row, True)
            phase = ("CLOSED_PRIOR_YEAR" if finish < date(as_of.year, 1, 1) else "CLOSED_THIS_YEAR" if finish < as_of
                     else "NOT_STARTED" if start > as_of else "ACTIVE")
            phases[phase] += 1
            output = status[row["project_model"]]
            label = "research " + row["project_model"]
            equal(output["remaining_fund"], total - spent, label + " remaining")
            equal(output["pending_receipt"], max(total - received, Decimal(0)), label + " pending receipt")
            equal(output["arrears_fund"], amount(row["arrears_fund"]), label + " arrears")
            equal(output["project_phase_code"], phase, label + " phase")
        evidence["researchFund"] = {"projects": len(funds), "phases": dict(phases),
                                    "closedPriorYearArrears": str(sum(amount(r["arrears_fund"]) for r in funds
                                                                      if status[r["project_model"]]["project_phase_code"] == "CLOSED_PRIOR_YEAR"))}

        contracts = read_rows(root, "ods_finance_contract_balance")
        expected = defaultdict(lambda: {"PREPAID": Decimal(0), "PAYABLE": Decimal(0), "OTHER": Decimal(0)})
        for row in contracts:
            kind = {"1": "PREPAID", "2": "PAYABLE"}.get(row["subject_code"].strip()[:1], "OTHER")
            expected[row["dept_name"]][kind] += amount(row["balance"])
        outputs = table("biz_dws_contract_balance_by_dept")
        equal(len(outputs), len(expected), "contract department grain")
        for row in outputs:
            sums = expected[row["dept_name"]]
            equal((row["prepaid_balance"], row["payable_balance"], row["other_balance"]),
                  (sums["PREPAID"], sums["PAYABLE"], sums["OTHER"]), "contract " + row["dept_name"])
        evidence["contractBalance"] = {"rows": len(contracts), "departments": len(expected)}

        people = read_rows(root, "ods_finance_aux_balance_personal")
        threshold = next(r["threshold_amount"] for r in table("dim_personal_attention_level") if r["code"] == "LARGE_LOAN")
        attention = Counter()
        detail = {(r["employee_name"], r["subject_code"]): r for r in table("biz_dwd_aux_balance_personal")}
        dept_sums = defaultdict(lambda: [Decimal(0), Decimal(0), Decimal(0)])
        for row in people:
            value = amount(row["balance"])
            loan = row["subject_code"][:4] in ("1122", "1221")
            code = ("SETTLED" if value == 0 else "CREDIT" if value < 0 else "LARGE_LOAN" if loan and value >= threshold
                    else "OUTSTANDING" if loan else "DEBIT_REVIEW")
            attention[code] += 1
            equal(detail[(row["employee_name"], row["subject_code"])]["attention_code"], code,
                  "personal " + row["employee_name"] + " " + row["subject_code"])
            sums = dept_sums[row["employee_dept"]]
            sums[0] += max(value, Decimal(0))
            sums[1] += max(-value, Decimal(0))
            sums[2] += value
        outputs = table("biz_dws_aux_balance_personal_by_dept")
        equal(len(outputs), len(dept_sums), "personal department grain")
        for row in outputs:
            equal([row["debit_total"], row["credit_total"], row["net_balance"]], dept_sums[row["employee_dept"]],
                  "personal " + row["employee_dept"])
        evidence["personalBalance"] = {"rows": len(people), "attention": dict(attention)}

        # 科研采购合同执行情况: one row per statistical year and contract, amounts in 万元.
        research = read_rows(root, "ods_finance_research_contract")
        detail = {(int(r["contract_year"]), r["contract_no"]): r for r in table("biz_dwd_research_contract")}
        equal(len(detail), len(research), "research contract year x contract grain")
        units = defaultdict(lambda: {"contracts": set(), "contract_amount": Decimal(0), "labor_cost": Decimal(0),
                                     "prepaid_amount": Decimal(0), "payable_amount": Decimal(0)})
        fields = ["contract_amount", "labor_cost", "prepaid_amount", "payable_amount"]
        for row in research:
            year = int(re.search(r"\d{4}", row["contract_year"]).group())
            output = detail[(year, row["contract_no"])]
            for field in fields:
                equal(output[field], amount(row[field]) if row[field] else None,
                      "research contract " + row["contract_no"] + " " + str(year) + " " + field)
            sums = units[(year, row["resp_unit"] or "未分配")]
            sums["contracts"].add(row["contract_no"])
            for field in fields:
                sums[field] += amount(row[field])
        outputs = table("biz_dws_research_contract_by_unit")
        equal(len(outputs), len(units), "research contract year x unit grain")
        for row in outputs:
            sums = units[(row["contract_year"], row["resp_unit"])]
            equal([row["contract_count"]] + [row[f] for f in fields], [len(sums["contracts"])] + [sums[f] for f in fields],
                  "research contract " + str(row["contract_year"]) + " " + row["resp_unit"])
        evidence["researchContract"] = {"rows": len(research), "years": sorted({k[0] for k in units}),
                                        "yearUnits": len(units)}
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

            # S10DC-191: 项目编号 is the device number; completion status and overdue days follow the same as-of date.
            def root_of(key):
                while key in tasks and tasks[key]["parent_device_no"]:
                    key = tasks[key]["parent_device_no"]
                return key if key in tasks else None

            risks = read_rows(root, "ods_eqp_risk")
            board = {(r["device_no"], r["risk_name"]): r for r in table("biz_ads_eqp_risk_board")}
            equal(len(board), len(risks), "one risk board row per risk")
            statuses = Counter()
            for row in risks:
                control, actual = fixture_date(row["control_finish_date"]), fixture_date(row["actual_finish_date"])
                status = (("DONE_UNPLANNED" if not control else "DONE_ON_TIME" if actual <= control else "DONE_LATE") if actual else
                          "NO_PLAN" if not control else "OVERDUE" if control < as_of else
                          "DUE_SOON" if control <= as_of + timedelta(days=30) else "PENDING")
                overdue = (as_of - control).days if status == "OVERDUE" else (actual - control).days if status == "DONE_LATE" else 0
                output = board[(row["project_no"], row["risk_name"])]
                label = "risk " + row["project_no"] + "/" + row["risk_name"]
                equal(output["status_code"], status, label + " status")
                equal(output["overdue_days"], overdue, label + " overdue days")
                equal(output["root_task_no"], root_of(row["project_no"]), label + " root device")
                equal(output["risk_level"], row["risk_level"], label + " level")
                statuses[status] += 1
            monthly = table("biz_dws_eqp_risk_monthly")
            for field, column in [("due_cnt", "control_finish_date"), ("done_cnt", "actual_finish_date")]:
                observed = Counter()
                for row in monthly:
                    observed[row["stat_month"]] += row[field]
                expected = Counter(fixture_date(r[column]).strftime("%Y-%m") for r in risks if fixture_date(r[column]))
                equal({k: v for k, v in observed.items() if v}, dict(expected), "risks by month " + field)
            evidence["equipmentRisks"] = {"asOfDate": str(as_of), "risks": len(risks), "statuses": dict(statuses)}
    return {"status": "PASS", "assertions": assertions, "evidence": evidence,
            "coverage": "Selected CSV-based monetary totals, grains, finance cycle/phase/attention rules and equipment dates/statuses; not exhaustive validation of all 93 PJM metrics or customer-approved business rules"}
