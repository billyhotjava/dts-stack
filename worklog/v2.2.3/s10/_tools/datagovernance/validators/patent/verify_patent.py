"""Independent workbook-to-warehouse and screen-query acceptance oracle."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import datetime as dt
import itertools
import json
import sys
from collections import Counter
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
HERE = ASSETS / "06-delivery/acceptance/patent"
IT = ASSETSs[1]
sys.path.insert(0, str(IT))
sys.path.insert(0, str(IT / "../_tools/datagovernance/validators/finance"))
from manage import read_xlsx
from run_screen_sql import render
TYPE_CODES = {"发明": "PT-INVENTION", "实用类型": "PT-PRACTICAL", "新型": "PT-NEW", "其他": "PT-OTHER"}

def workbook_rows(path):
    values = read_xlsx(Path(path), "Sheet1")
    def date(value):
        return dt.date.fromisoformat(value.strip()) if value.strip() else None
    return [{"no": r[3].strip(), "name": r[1].strip(), "type": r[2].strip(), "department": r[9].strip(),
             "application": date(r[4]), "authorization": date(r[5]), "publication": date(r[6]),
             "status": r[11].strip()} for r in values[1:]]

def quality(row):
    return bool(row["authorization"] and row["publication"] and row["publication"] > row["authorization"])

def verify_patent(connection, workbook, screen_file, expected_ods_rows=100, empty=False):
    rows = [] if empty else workbook_rows(workbook)
    screen = json.loads(Path(screen_file).read_text())
    with connection.cursor() as cur:
        cur.execute("select count(*), count(distinct id), count(_dts_import_time) from public.ods_patent_register")
        assert cur.fetchone() == (expected_ods_rows,) * 3, "ODS rows/identity/timestamps"
        cur.execute("select patent_no, patent_name, patent_type_code, patent_type_raw, department_name, "
                    "application_date, authorization_date, first_publication_date, patent_status_code, is_quality_issue "
                    "from public.biz_dwd_patent_register order by patent_no")
        actual = cur.fetchall()
        expected = sorted([(r["no"], r["name"], TYPE_CODES[r["type"]], r["type"], r["department"],
                            r["application"], r["authorization"], r["publication"],
                            "AUTHORIZED" if r["status"] == "已授权" else "FORMALLY_ACCEPTED", quality(r)) for r in rows])
        assert actual == expected, "DWD differs from independent Excel values"
        cur.execute("select coalesce(sum(application_count),0), coalesce(sum(authorization_count),0), "
                    "coalesce(sum(publication_count),0) from public.biz_dws_patent_monthly")
        assert list(cur.fetchone()) == [len(rows), sum(bool(r["authorization"]) for r in rows),
                                      sum(bool(r["publication"]) for r in rows)], "monthly totals"
    cases = [{"department": "", "patentType": "", "reportYear": ""}]
    if rows:
        depts = sorted({r["department"] for r in rows})
        types = sorted(TYPE_CODES[t] for t in {r["type"] for r in rows})
        years = sorted({str(r["application"].year) for r in rows})
        cases += [{**cases[0], k: v} for k, values in zip(cases[0], [depts, types, years]) for v in values]
        cases += [dict(zip(cases[0], v)) for v in itertools.product(depts, types, years)]
        cases += [{**cases[0], "department": "不存在的部门"}, {**cases[0], "reportYear": "2099"}]
    fixtures, executions = {}, 0
    for values in cases:
        selected = [r for r in rows if
                    (not values["department"] or r["department"] == values["department"]) and
                    (not values["patentType"] or TYPE_CODES[r["type"]] == values["patentType"]) and
                    (not values["reportYear"] or str(r["application"].year) == values["reportYear"])]
        total = len(selected)
        granted = sum(bool(r["authorization"]) for r in selected)
        metrics = {"total": total, "granted": granted,
                   "pending": sum(r["status"] == "已受理" and not r["authorization"] for r in selected),
                   "rate": float((Decimal(100) * granted / total).quantize(Decimal('0.1'), rounding=ROUND_HALF_UP)) if total else None,
                   "published": sum(bool(r["publication"]) for r in selected),
                   "quality": sum(quality(r) for r in selected)}
        for comp in screen["components"]:
            query = comp.get("dataSource", {}).get("sqlConfig", {}).get("query")
            if not query:
                continue
            with connection.cursor() as cur:
                cur.execute(render(query, values))
                columns = [d.name for d in cur.description]
                result = cur.fetchall()
            executions += 1
            cid = comp["id"]
            if cid.startswith("pat-kpi-"):
                key = cid[len("pat-kpi-"):]
                got = result[0][0]
                expected = metrics[key]
                assert (float(got) if got is not None else None) == expected, (cid, values, got, expected)
            if cid == "pat-type-pie":
                assert {r[0]: r[1] for r in result} == dict(Counter(r["type"] for r in selected)), (cid, values)
            if cid == "pat-monthly-trend":
                assert sum(r[1] for r in result) == total, (cid, values, "applications")
                assert sum(r[2] for r in result) == granted, (cid, values, "authorizations")
                assert len({r[0] for r in result}) == len(result)
            if cid == "pat-department-ranking":
                assert sum(r[1] for r in result) == total and sum(r[2] for r in result) == granted
            if cid in {"pat-grant-table", "pat-application-table", "pat-quality-table"}:
                count = {"pat-grant-table": granted, "pat-application-table": total, "pat-quality-table": metrics["quality"]}[cid]
                assert len(result) == min(count, 100), (cid, values, len(result), count)
            if values == cases[0]:
                fixtures[query] = {"screen": Path(screen_file).name, "component": cid, "cols": columns,
                                   "rows": result, "error": None}
    return {"status": "PASS", "sourceRows": len(rows), "odsRows": expected_ods_rows, "filterCases": len(cases),
            "sqlExecutions": executions, "sourceTypeCounts": dict(Counter(r["type"] for r in rows)),
            "metrics": {"total": len(rows), "authorized": sum(bool(r["authorization"]) for r in rows),
                        "acceptedPending": sum(r["status"] == "已受理" and not r["authorization"] for r in rows),
                        "publicationDates": sum(bool(r["publication"]) for r in rows),
                        "dateOrderToReview": sum(quality(r) for r in rows)}}, fixtures

if __name__ == "__main__":
    import psycopg2
    connection = psycopg2.connect(host="127.0.0.1", user="postgres", password="isolated_package_qa", dbname="biadmin")
    connection.autocommit = True
    result, fixtures = verify_patent(connection, ASSETS / "02-ingestion/patent/9259_专利测试数据_20260204.xlsx",
                                     ASSETS / "05-applications/patent/current/s10-patent-overview.json")
    print(json.dumps(result, ensure_ascii=False, indent=2))
    connection.close()
