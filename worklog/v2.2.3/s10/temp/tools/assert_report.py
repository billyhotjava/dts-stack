"""Compare the packaged report with the separately generated expected test results."""
from __future__ import annotations

import json
from decimal import Decimal
from pathlib import Path

from build_test_data import AMOUNTS, FIELDS, summary
from run_screen_sql import render


def verify(connection, kit: Path, phase_name: str):
    case = json.loads((kit / "test-data/expected/expected-results.json").read_text())["cases"][phase_name]
    records = case["records"]
    for row in records:
        for field in AMOUNTS:
            row[field] = Decimal(row[field]) if row[field] is not None else None
    wanted = {(r["contract_year"], r["contract_no"]): r for r in records}
    queries = {c["id"]: c["dataSource"]["sqlConfig"]["query"] for c in json.loads((kit / "s10-fin-research-contract.json").read_text())["components"] if c.get("dataSource")}
    assertions = 0

    def equal(actual, expected, label):
        nonlocal assertions
        assertions += 1
        assert actual == expected, (phase_name, label, actual, expected)

    with connection.cursor() as cur:
        cur.execute("select count(*) from public.ods_finance_research_contract")
        equal(cur.fetchone()[0], case["raw_rows"], "ODS rows")
        cur.execute("select " + ",".join(FIELDS) + " from public.biz_dwd_research_contract")
        detail = cur.fetchall()
        equal(len(detail), case["detail_rows"], "all-year detail rows")
        equal(len({(r[0], r[1]) for r in detail}), len(detail), "year x contract uniqueness")
        for row in detail:
            equal(list(row), [wanted[(row[0], row[1])][f] for f in FIELDS], "detail " + str(row[:2]))
        cur.execute("select contract_year,resp_unit,contract_count,contract_amount,labor_cost,prepaid_amount,payable_amount,record_count from public.biz_dws_research_contract_by_unit")
        units = cur.fetchall()
        expected_units = {(int(year), unit): values for year, totals in case["years"].items() for unit, values in totals["units"].items()}
        equal(len(units), len(expected_units), "unit summary rows")
        for row in units:
            target = expected_units[(row[0], row[1])]
            equal(list(row[2:]), [target["contract_count"]] + [Decimal(target[f]) for f in AMOUNTS] + [target["contract_count"]], "unit summary " + str(row[:2]))
        cases = [{}] + [{"filterYear": year} for year in case["years"]]
        if records:
            cases += [{"filterUnit": "测试总体室"}, {"filterUnit": "未分配"}, {"filterParty": "测试研究方01"},
                      {"filterYear": "2026", "filterUnit": "测试总体室", "filterParty": "测试研究方01"}]
        for values in cases:
            year = int(values["filterYear"]) if values.get("filterYear") else case["latest_year"]
            selected = [r for r in records if r["contract_year"] == year
                        and (not values.get("filterUnit") or (r["resp_unit"] or "未分配") == values["filterUnit"])
                        and (not values.get("filterParty") or r["research_party"] == values["filterParty"])]
            total = summary(selected)
            for suffix, field in [("count", "contract_count")] + list(zip(["amount", "labor", "prepaid", "payable"], AMOUNTS)):
                cur.execute(render(queries["fk-kpi-" + suffix], values))
                equal(cur.fetchone()[0], total[field], "KPI " + suffix + " " + str(values))
            cur.execute(render(queries["fk-chart-unit"], values))
            chart_units = {row[0]: list(row[1:]) for row in cur.fetchall()}
            equal(chart_units, {unit: [s[f] for f in AMOUNTS] for unit, s in total["units"].items()}, "unit chart " + str(values))
            cur.execute(render(queries["fk-chart-party"], values))
            party_rows = cur.fetchall()
            equal(dict(party_rows), {r["research_party"]: r["contract_amount"] for r in total["top10_parties"]}, "Top 10 " + str(values))
            equal([r[1] for r in party_rows], sorted(r[1] for r in party_rows), "horizontal chart ordering")
            cur.execute(render(queries["fk-detail-table"], values))
            table_rows = cur.fetchall()
            expected_table = {}
            for row in selected:
                money = [format(row[f], ",.2f") if row[f] is not None else "—" for f in AMOUNTS]
                expected_table[row["contract_no"]] = [str(row["contract_year"]), row["contract_no"], row["contract_name"], row["research_party"]] + money + [row["resp_person"], row["resp_unit"] or "未分配"]
            equal({r[1]: list(r) for r in table_rows}, expected_table, "formatted detail table " + str(values))
        if records:
            equal(case["default_kpis"]["research_party_groups"] > 10, True, "enough parties to exercise Top 10")
    return {"status": "PASS", "assertions": assertions, "rawRows": case["raw_rows"], "detailRows": case["detail_rows"],
            "latestYear": case["latest_year"], "defaultContracts": case["default_kpis"]["contract_count"],
            "defaultContractAmount": case["default_kpis"]["contract_amount"], "screenFilterCases": len(cases)}
