"""Generate deterministic, fictional test workbooks for the standalone research-contract report."""
from __future__ import annotations

import copy
import csv
import importlib.util
import json
import sys
from collections import defaultdict
from decimal import Decimal
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
TEMP = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("finance_workbook_writer", ROOT / "worklog/v2.2.3/s10/_tools/datagovernance/generators/finance/build_test_xlsx.py")
writer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(writer)
FIELDS = writer.RESEARCH_CONTRACT_COLUMNS
HEADERS = writer.RESEARCH_CONTRACT_HEADER
AMOUNTS = ["contract_amount", "labor_cost", "prepaid_amount", "payable_amount"]
UNITS = ["测试总体室", "测试动力室", "测试控制室", "测试结构室", "测试制导室", "测试电气室"]


def contract(year, number):
    amount = Decimal(100 + number * 25) + Decimal(number) / 100
    if year == 2026 and number == 12:
        amount = Decimal("1234.56")
    row = {"contract_year": year, "contract_no": "TEST-KY-%03d" % number,
           "contract_name": "测试科研采购合同%03d" % number, "research_party": "测试研究方%02d" % ((number - 1) % 12 + 1),
           "contract_amount": amount, "labor_cost": Decimal(20 + number * 2 + (year - 2024) * 3),
           "prepaid_amount": (amount / 5).quantize(Decimal("0.01")),
           "payable_amount": Decimal(0) if number % 4 == 0 else (amount / 10).quantize(Decimal("0.01")),
           "resp_person": "测试责任人%02d" % number, "resp_unit": UNITS[(number - 1) % len(UNITS)], "_raw": {}}
    if year == 2026:
        if number == 5: row["_raw"]["contract_year"] = "2026年"
        if number == 6:
            row["_raw"]["contract_year"] = "2026.0"
            row["labor_cost"] = None
        if number == 7: row["resp_unit"] = None
        if number == 8: row["research_party"] = None
        if number == 12: row["_raw"]["contract_amount"] = "1,234.56"
        if number == 18: row["_raw"]["contract_amount"] = "５５０．１８"
        if number == 20: row["_raw"]["contract_amount"] = "6.002E2"
        if number == 24:
            for field in AMOUNTS: row[field] = Decimal(0)
    return row


def cells(row):
    result = []
    for field in FIELDS:
        value = row.get("_raw", {}).get(field, row[field])
        result.append("" if value is None else float(value) if isinstance(value, Decimal) else value)
    return result


def write_input(name, rows):
    folder = TEMP / "test-data/input"
    folder.mkdir(parents=True, exist_ok=True)
    values = [cells(row) for row in rows]
    writer.write_xlsx(folder / (name + ".xlsx"), "科研采购合同执行情况", [HEADERS] + values)
    with (folder / (name + ".csv")).open("w", encoding="utf-8-sig", newline="") as stream:
        csv_writer = csv.writer(stream)
        csv_writer.writerow(FIELDS)
        csv_writer.writerows([[writer.number(v) if isinstance(v, (int, float)) else v for v in row] for row in values])


def summary(rows):
    parties, units = defaultdict(Decimal), {}
    totals = {field: Decimal(0) for field in AMOUNTS}
    for row in rows:
        unit = row["resp_unit"] or "未分配"
        aggregate = units.setdefault(unit, {"contract_count": 0, **{field: Decimal(0) for field in AMOUNTS}})
        aggregate["contract_count"] += 1
        parties[row["research_party"] or "未填写"] += row["contract_amount"]
        for field in AMOUNTS:
            value = row[field] or Decimal(0)
            totals[field] += value
            aggregate[field] += value
    ranked = sorted(parties.items(), key=lambda item: (-item[1], item[0]))[:10]
    return {"contract_count": len(rows), **totals, "units": units,
            "top10_parties": [{"research_party": name, "contract_amount": value} for name, value in ranked],
            "research_party_groups": len(parties)}


def phase(raw_rows):
    effective = {}
    for row in raw_rows:
        effective[(row["contract_year"], row["contract_no"])] = row
    records = list(effective.values())
    years = sorted({row["contract_year"] for row in records})
    latest = years[-1] if years else None
    return {"raw_rows": len(raw_rows), "detail_rows": len(records), "latest_year": latest,
            "records": [{key: value for key, value in row.items() if key != "_raw"} for row in records],
            "years": {str(year): summary([row for row in records if row["contract_year"] == year]) for year in years},
            "default_kpis": summary([row for row in records if row["contract_year"] == latest])}


def main():
    baseline = [contract(year, number) for year, count in [(2024, 4), (2025, 8), (2026, 24)] for number in range(1, count + 1)]
    changes = [copy.deepcopy(next(row for row in baseline if row["contract_year"] == 2026 and row["contract_no"] == "TEST-KY-%03d" % number)) for number in [3, 6, 7, 12]]
    for row in changes: row["_raw"] = {}
    for field, increment in [("contract_amount", "50.25"), ("labor_cost", "5"), ("prepaid_amount", "10.50"), ("payable_amount", "2.25")]:
        changes[0][field] += Decimal(increment)
    changes[0]["resp_unit"] = "测试新增单位"
    changes[1]["labor_cost"] = Decimal("12.34")
    changes[2]["resp_unit"] = "测试总体室"
    changes[3]["contract_amount"] = Decimal("1250.00")
    changes[3]["_raw"]["contract_amount"] = "1,250.00"
    additions = [contract(2026, 25), contract(2026, 26)]
    additions[0].update(contract_amount=Decimal("0.25"), labor_cost=Decimal(0), prepaid_amount=Decimal(0), payable_amount=Decimal(0), resp_unit="测试总体室", research_party="测试研究方01")
    additions[1].update(contract_amount=Decimal("5000.50"), labor_cost=Decimal("500.05"), prepaid_amount=Decimal("1000.10"), payable_amount=Decimal("500.05"), resp_unit="测试新增单位", research_party="测试研究方13")
    for name, rows in [("01_基础数据", baseline), ("02_重复导入更正", changes), ("03_新增合同", additions), ("04_空数据模板", [])]:
        write_input(name, rows)
    expected = {"version": 1, "data_kind": "FICTIONAL_TEST_DATA", "amount_unit": "万元",
                "cases": {"empty": phase([]), "baseline": phase(baseline), "correction": phase(baseline + changes), "incremental": phase(baseline + changes + additions)}}
    folder = TEMP / "test-data/expected"
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "expected-results.json").write_text(json.dumps(expected, ensure_ascii=False, indent=2, default=str) + "\n")
    with (folder / "expected-kpis.csv").open("w", encoding="utf-8-sig", newline="") as stream:
        out = csv.writer(stream)
        out.writerow(["阶段", "ODS原始行数", "有效明细行数", "默认年度", "默认合同数", "合同经费(万元)", "人工成本(万元)", "预付账款(万元)", "应付款(万元)"])
        for name, case in expected["cases"].items():
            out.writerow([name, case["raw_rows"], case["detail_rows"], case["latest_year"] or "", case["default_kpis"]["contract_count"]] + [str(case["default_kpis"][f]) for f in AMOUNTS])
    print(json.dumps({name: {"rawRows": case["raw_rows"], "detailRows": case["detail_rows"], "latestYear": case["latest_year"], "defaultContracts": case["default_kpis"]["contract_count"], "defaultAmount": str(case["default_kpis"]["contract_amount"])} for name, case in expected["cases"].items()}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
