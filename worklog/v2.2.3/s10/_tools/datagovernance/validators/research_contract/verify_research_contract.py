"""CSV oracle for the standalone research-contract package; used only in isolated QA."""
from __future__ import annotations

import csv
import json
from collections import defaultdict
from decimal import Decimal
from pathlib import Path


def verify(connection, fixture: Path, screen: Path, raw_rows: int, corrected=False, minimum_source_id=0):
    from run_screen_sql import render

    with fixture.open(encoding="utf-8-sig", newline="") as stream:
        inputs = list(csv.DictReader(stream)) if raw_rows else []
    expected = {}
    fields = ["contract_amount", "labor_cost", "prepaid_amount", "payable_amount"]
    for row in inputs:
        key = (int(row["contract_year"]), row["contract_no"])
        values = {field: Decimal(row[field].replace(",", "")) if row[field] else None for field in fields}
        if corrected and key == (2026, "KY-HT-2026-009"):
            values["contract_amount"] += 10
        expected[key] = dict(row, **values)
    assertions = 0

    def equal(actual, wanted, label):
        nonlocal assertions
        assertions += 1
        assert actual == wanted, (label, actual, wanted)

    with connection.cursor() as cur:
        cur.execute("select count(*) from public.ods_finance_research_contract")
        equal(cur.fetchone()[0], raw_rows, "raw ODS rows")
        cur.execute("select contract_year,contract_no,contract_amount,labor_cost,prepaid_amount,payable_amount,resp_unit,source_row_id from public.biz_dwd_research_contract")
        detail = cur.fetchall()
        equal(len(detail), len(expected), "detail grain")
        equal(len({(r[0], r[1]) for r in detail}), len(detail), "year x contract uniqueness")
        units = defaultdict(lambda: [0, Decimal(0), Decimal(0), Decimal(0), Decimal(0), 0])
        for row in detail:
            key = (row[0], row[1])
            wanted = expected[key]
            equal(list(row[2:6]), [wanted[f] for f in fields], "contract amounts " + str(key))
            equal(row[6], wanted["resp_unit"] or None, "responsible unit " + str(key))
            equal(row[7] > minimum_source_id, True, "latest batch " + str(key))
            total = units[(row[0], row[6] or "未分配")]
            total[0] += 1
            total[5] += 1
            for i, field in enumerate(fields, 1):
                total[i] += wanted[field] or Decimal(0)
        cur.execute("select contract_year,resp_unit,contract_count,contract_amount,labor_cost,prepaid_amount,payable_amount,record_count from public.biz_dws_research_contract_by_unit")
        summaries = cur.fetchall()
        equal(len(summaries), len(units), "year x unit grain")
        for row in summaries:
            equal(list(row[2:]), units[(row[0], row[1])], "unit totals " + str(row[:2]))
        cur.execute("select table_name,data_type from information_schema.columns where table_schema='public' and column_name='etl_time' order by table_name")
        equal(cur.fetchall(), [(name, "timestamp without time zone") for name in ["biz_dwd_research_contract", "biz_dws_research_contract_by_unit"]], "1107 timestamp compatibility")
        queries = {c["id"]: c["dataSource"]["sqlConfig"]["query"] for c in json.loads(screen.read_text())["components"] if c.get("dataSource")}
        years = sorted({key[0] for key in expected})
        cases = [({}, years[-1] if years else None)] + [({"filterYear": str(year)}, year) for year in years]
        kpis = [("count", None)] + list(zip(["amount", "labor", "prepaid", "payable"], fields))
        for values, year in cases:
            selected = [row for key, row in expected.items() if key[0] == year]
            for suffix, field in kpis:
                cur.execute(render(queries["fk-kpi-" + suffix], values))
                wanted = len(selected) if field is None else sum((row[field] or Decimal(0) for row in selected), Decimal(0))
                equal(cur.fetchone()[0], wanted, "screen KPI " + suffix + " " + str(year))
    return {"status": "PASS", "assertions": assertions, "rawRows": raw_rows, "detailRows": len(detail), "yearUnits": len(units),
            "years": years, "correctedLatestBatch": corrected, "timestampWithoutTimeZone": True}
