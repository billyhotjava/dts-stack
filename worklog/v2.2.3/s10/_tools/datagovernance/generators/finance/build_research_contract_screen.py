"""Build the 科研采购合同执行情况 screen (s10-fin-research-contract.json) as importable JSON.

Same look as the four current finance screens: blue gradient header with the filters, white cards on the light
glacier canvas, and the S10DC-216 font standard (indicator values 30px, axis labels 17px, table 16px). Those four files
are 06patch copies; build_finance_screens.py predates S10DC-216 and must not be rerun over them. This script writes
only the new screen and its line in current/SHA256SUMS.

Data: public.biz_dwd_research_contract, one row per statistical year and contract, amounts in 万元. The same contract
appears once per year, so every query is limited to one year: the selected 年份, or the latest year when none is
selected (an empty filter drops the optional [[ ... ]] block and MAX() then covers all years).

Usage: python3 build_research_contract_screen.py
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
from asset_paths import ASSETS

import hashlib
import json
import sys

OUT = ASSETS / "05-applications/finance/current"
SID = "s10-fin-research-contract"
DB = "{{DATABASE_ID}}"
W, H, GUTTER = 1920, 1080, 20

C = {
    "canvas": "#EEF3F9", "panel": "#FFFFFF", "border": "#DCE4EE", "chip": "#EAF2FD", "chipBorder": "#C9DCF5",
    "header": "linear-gradient(90deg, #2F6FD6 0%, #4A90F0 60%, #5AA0F7 100%)",
    "text": "#1E2833", "muted": "#5A6878", "white": "#FFFFFF", "headerNote": "#E3EEFF",
    "blue": "#3A7BDB", "green": "#2FAE5E", "orange": "#E39A2D", "red": "#D84B4B", "gray": "#9AAAC0", "teal": "#2A9D8F",
    "tableHead": "#DCE6F2", "tableEven": "#F5F8FC", "tableHover": "#EAF1FC", "tableBorder": "#E2E7EE", "tableBody": "#2B3746",
}

TABLE = "public.biz_dwd_research_contract"
BINDINGS = ["filterYear", "filterUnit", "filterParty"]
YEAR_SCOPE = (f"d.contract_year = (SELECT MAX(y.contract_year) FROM {TABLE} y "
              "WHERE 1=1 [[ AND y.contract_year = CAST({{filterYear}} AS INTEGER) ]])")
UNIT = "COALESCE(d.resp_unit, '未分配')"
WHERE = (f"WHERE {YEAR_SCOPE} [[ AND {UNIT} = {{{{filterUnit}}}} ]] "
         "[[ AND d.research_party = {{filterParty}} ]]")


def component(cid, kind, name, x, y, w, h, z, config, sql=None, bindings=(), max_rows=500):
    item = {"id": cid, "type": kind, "name": name, "x": x, "y": y, "width": w, "height": h, "zIndex": z,
            "locked": False, "visible": True, "config": config}
    if sql:
        item["dataSource"] = {"type": "sql", "sqlConfig": {
            "databaseId": DB, "query": sql.strip(), "queryTimeoutSeconds": 30, "maxRows": max_rows,
            "parameterBindings": [{"name": b, "variableKey": b} for b in bindings]}, "sourceType": "sql"}
    return item


def shape(cid, name, x, y, w, h, fill, border="transparent", width=0, radius=14, z=1):
    return component(cid, "shape", name, x, y, w, h, z, {"shapeType": "rect", "fillColor": fill,
                                                         "borderColor": border, "borderWidth": width, "radius": radius})


def text(cid, name, x, y, w, h, value, size, color, weight="400", align="flex-start", z=10):
    return component(cid, "title", name, x, y, w, h, z, {"text": value, "fontSize": size, "fontWeight": weight,
                                                         "color": color, "textAlign": align})


def header(prefix, title, subtitle):
    return [shape(f"{prefix}-header-bg", "标题栏背景", GUTTER, 16, W - 2 * GUTTER, 92, C["header"], radius=18),
            text(f"{prefix}-header-title", "大屏标题", 48, 26, 620, 44, title, 30, C["white"], "700"),
            text(f"{prefix}-header-subtitle", "英文副标题", 48, 70, 620, 26, subtitle, 15, C["headerNote"]),
            component(f"{prefix}-header-date", "datetime", "当前日期", 1700, 62, 180, 30, 10,
                      {"color": C["headerNote"], "fontSize": 15, "format": "YYYY-MM-DD HH:mm:ss", "textAlign": "flex-end"})]


def filter_bar(prefix, filters):
    """Filters at the same header positions as the other finance screens (932 / 1188 / 1444)."""
    items, x = [], 932
    for spec in filters:
        config = {"label": spec["label"], "variableKey": spec["var"], "placeholder": spec.get("placeholder", "全部"),
                  "labelColor": C["white"], "labelFontSize": 15, "inputBackground": C["chip"],
                  "inputBorderColor": C["chipBorder"], "inputTextColor": C["text"],
                  "optionSourceMode": "data", "dataOptionLabelField": "label", "dataOptionValueField": "value",
                  "dataOptionMax": 200, "optionBackground": C["panel"], "optionTextColor": C["text"]}
        items.append(component(f"{prefix}-filter-{spec['var']}", "filter-select", f"{spec['label']}筛选", x, 24,
                               240, 64, 20, config, spec["sql"], spec.get("bindings", ()), 200))
        x += 256
    return items


def card(prefix, key, title, unit, sql, x, y, w, h, accent, caption, definition, precision=2):
    note = {"displayName": title, "definition": definition, "unit": unit, "sourceTable": TABLE,
            "frequency": "随财务数据批次刷新"}
    return [shape(f"{prefix}-kpi-{key}-bg", f"{title}卡片", x, y, w, h, C["panel"], C["border"], 1),
            text(f"{prefix}-kpi-{key}-dot", f"{title}标记", x + w - 140, y + 10, 120, 32, "●", 18, accent, "400", "flex-end", z=5),
            component(f"{prefix}-kpi-{key}", "number-card", title, x + 8, y + 8, w - 16, h - 44, 20, {
                "title": title, "value": 0, "suffix": unit, "precision": precision, "titleFontSize": 16,
                "valueFontSize": 30, "titleColor": C["text"], "valueColor": C["text"], "backgroundColor": "transparent",
                "valueField": "value", "metricNote": note}, sql, BINDINGS),
            text(f"{prefix}-kpi-{key}-caption", f"{title}说明", x + 20, y + h - 34, w - 40, 24, caption, 13, accent, "600")]


def section(cid, title, x, y, w, h):
    """White card with a heading; content box is (x + 16, y + 52, w - 32, h - 64)."""
    return [shape(f"{cid}-panel", f"{title}背景", x, y, w, h, C["panel"], C["border"], 1),
            text(f"{cid}-title", f"{title}标题", x + 20, y + 14, w - 40, 30, title, 19, C["text"], "700")]


def inside(x, y, w, h):
    return x + 16, y + 52, w - 32, h - 64


def bar(cid, name, box, sql, x_field, series, colors, **extra):
    config = {"title": "", "titleFontSize": 0, "xAxisField": x_field,
              "series": [{"name": n, "field": f} for n, f in series], "seriesColors": colors,
              "legend": {"show": len(series) > 1, "color": C["muted"]}, "legendFontSize": 13, "axisFontSize": 17,
              "axisLabelColor": C["muted"], "seriesLabelPosition": "top", "chartPaddingTop": 40,
              "chartPaddingBottom": 28, "chartPaddingLeft": 12, "chartPaddingRight": 20, "stackMode": "off",
              "horizontal": False, "xAxisLabelRotate": 0, **extra}
    return component(cid, "bar-chart", name, *box, 20, config, sql, BINDINGS)


def table(cid, name, box, sql, columns):
    config = {"title": "", "titleFontSize": 0, "showHeader": True, "freezeHeader": True, "enableSort": False,
              "autoPageSize": True, "fontSize": 16, "headerFontSize": 16, "minColumnWidth": 48,
              "headerBackground": C["tableHead"], "headerColor": C["text"], "bodyColor": C["tableBody"],
              "backgroundColor": C["panel"], "bodyBackground": C["panel"], "oddRowBackground": C["panel"],
              "evenRowBackground": C["tableEven"], "stripeColor": C["tableEven"], "rowHoverBackground": C["tableHover"],
              "borderColor": C["tableBorder"],
              "columns": [{"source": n, "alias": n, "align": a} for n, a in columns]}
    return component(cid, "table", name, *box, 20, config, sql, BINDINGS)


def money(expr):
    return f"COALESCE(TO_CHAR({expr}, 'FM999,999,999,990.00'), '—')"


def research_contract():
    p = "fk"
    c = header(p, "科研采购合同执行情况", "Research procurement contract execution")
    c += filter_bar(p, [
        {"label": "年份", "var": "filterYear", "placeholder": "最新年度",
         "sql": f"SELECT DISTINCT d.contract_year::text AS label, d.contract_year::text AS value FROM {TABLE} d "
                "WHERE d.contract_year IS NOT NULL ORDER BY 1 DESC"},
        {"label": "责任单位", "var": "filterUnit", "bindings": ["filterYear"],
         "sql": f"SELECT DISTINCT {UNIT} AS label, {UNIT} AS value FROM {TABLE} d WHERE {YEAR_SCOPE} ORDER BY 1"},
        {"label": "研究方", "var": "filterParty", "bindings": ["filterYear"],
         "sql": f"SELECT DISTINCT d.research_party AS label, d.research_party AS value FROM {TABLE} d "
                f"WHERE {YEAR_SCOPE} AND d.research_party IS NOT NULL ORDER BY 1"}])

    kpis = [
        ("count", "合同数", "个", f"SELECT COUNT(DISTINCT d.contract_no) AS value FROM {TABLE} d {WHERE}",
         C["blue"], "所选年度的合同（不选为最新年度）", "统计年度内不同合同编号的个数", 0),
        ("amount", "合同经费", "万元", f"SELECT COALESCE(SUM(d.contract_amount), 0) AS value FROM {TABLE} d {WHERE}",
         C["gray"], "合同经费合计", "Σ 合同经费（万元）", 2),
        ("labor", "人工成本", "万元", f"SELECT COALESCE(SUM(d.labor_cost), 0) AS value FROM {TABLE} d {WHERE}",
         C["teal"], "人工成本合计，空值不计", "Σ 人工成本（万元）", 2),
        ("prepaid", "预付账款", "万元", f"SELECT COALESCE(SUM(d.prepaid_amount), 0) AS value FROM {TABLE} d {WHERE}",
         C["orange"], "预付账款合计", "Σ 预付账款（万元）", 2),
        ("payable", "应付款", "万元", f"SELECT COALESCE(SUM(d.payable_amount), 0) AS value FROM {TABLE} d {WHERE}",
         C["green"], "应付款合计", "Σ 应付款（万元）", 2),
    ]
    kpi_w = (W - 2 * GUTTER - 4 * 16) // 5
    for i, (key, title, unit, sql, accent, caption, definition, precision) in enumerate(kpis):
        c += card(p, key, title, unit, sql, GUTTER + i * (kpi_w + 16), 120, kpi_w, 132, accent, caption, definition, precision)

    top, split, bottom = 268, 644, H - 16
    unit_box = (GUTTER, top, 1180, split - top)
    c += section(f"{p}-unit", "各责任单位合同执行情况（万元）", *unit_box)
    unit_sql = (f"SELECT {UNIT} AS resp_unit, COALESCE(SUM(d.contract_amount), 0) AS contract_amount, "
                "COALESCE(SUM(d.labor_cost), 0) AS labor_cost, COALESCE(SUM(d.prepaid_amount), 0) AS prepaid_amount, "
                f"COALESCE(SUM(d.payable_amount), 0) AS payable_amount FROM {TABLE} d {WHERE} "
                f"GROUP BY {UNIT} ORDER BY contract_amount DESC, resp_unit")
    c.append(bar(f"{p}-chart-unit", "各责任单位合同执行情况", inside(*unit_box), unit_sql, "resp_unit",
                 [("合同经费", "contract_amount"), ("人工成本", "labor_cost"), ("预付账款", "prepaid_amount"),
                  ("应付款", "payable_amount")], [C["gray"], C["teal"], C["orange"], C["green"]],
                 seriesLabelPosition="none"))

    party_x = GUTTER + 1180 + 16
    party_box = (party_x, top, W - GUTTER - party_x, split - top)
    c += section(f"{p}-party", "研究方合同经费（前 10，万元）", *party_box)
    # A horizontal bar draws the first row at the bottom, so the top 10 are returned smallest first.
    party_sql = ("SELECT t.research_party, t.contract_amount FROM (SELECT COALESCE(d.research_party, '未填写') AS research_party, "
                 f"COALESCE(SUM(d.contract_amount), 0) AS contract_amount FROM {TABLE} d {WHERE} "
                 "GROUP BY COALESCE(d.research_party, '未填写') ORDER BY contract_amount DESC, research_party LIMIT 10) t "
                 "ORDER BY t.contract_amount, t.research_party DESC")
    c.append(bar(f"{p}-chart-party", "研究方合同经费前10", inside(*party_box), party_sql, "research_party",
                 [("合同经费", "contract_amount")], [C["blue"]], horizontal=True, seriesLabelPosition="right"))

    detail_box = (GUTTER, split + 16, W - 2 * GUTTER, bottom - split - 16)
    c += section(f"{p}-detail", "合同执行明细（万元）", *detail_box)
    detail = (f'SELECT d.contract_year::text AS "年份", d.contract_no AS "合同编号", d.contract_name AS "合同名称", '
              f'd.research_party AS "研究方", {money("d.contract_amount")} AS "合同经费(万元)", '
              f'{money("d.labor_cost")} AS "人工成本", {money("d.prepaid_amount")} AS "预付账款", '
              f'{money("d.payable_amount")} AS "应付款", d.resp_person AS "责任人", {UNIT} AS "责任单位" '
              f"FROM {TABLE} d {WHERE} ORDER BY {UNIT}, d.contract_no")
    c.append(table(f"{p}-detail-table", "合同执行明细", inside(*detail_box), detail, [
        ("年份", "center"), ("合同编号", "center"), ("合同名称", "left"), ("研究方", "center"),
        ("合同经费(万元)", "right"), ("人工成本", "right"), ("预付账款", "right"), ("应付款", "right"),
        ("责任人", "center"), ("责任单位", "center")]))

    return {"schemaVersion": 2, "id": SID, "name": "科研采购合同执行情况",
            "description": "科研采购合同执行情况：合同数、合同经费、人工成本、预付账款、应付款；各责任单位汇总；"
                           "研究方合同经费前 10；合同执行明细。金额万元；年份为统计年度，不选时取最新年度。",
            "classification": "INTERNAL", "width": W, "height": H, "backgroundColor": C["canvas"], "theme": "glacier",
            # Changing the year clears unit and party (dependsOn). The runtime only clears direct dependents, so both
            # depend on the year and the party options do not narrow by unit: every remaining value is valid for the year.
            "globalVariables": [{"key": "filterYear", "label": "年份", "type": "string", "defaultValue": ""},
                                {"key": "filterUnit", "label": "责任单位", "type": "string", "defaultValue": "", "dependsOn": "filterYear"},
                                {"key": "filterParty", "label": "研究方", "type": "string", "defaultValue": "", "dependsOn": "filterYear"}],
            "components": c, "pages": []}


def problems(spec: dict) -> list[str]:
    """Components stay on the canvas, cards and panels do not overlap, ids are unique, bindings are declared."""
    found, boxes = [], []
    ids = [c["id"] for c in spec["components"]]
    if len(ids) != len(set(ids)):
        found.append("duplicate component ids")
    declared = {v["key"] for v in spec["globalVariables"]}
    for c in spec["components"]:
        if c["x"] < 0 or c["y"] < 0 or c["x"] + c["width"] > W or c["y"] + c["height"] > H:
            found.append(f"{c['id']} leaves the canvas")
        if c["type"] == "shape" and (c["id"].endswith("-panel") or c["id"].endswith("-bg")):
            boxes.append((c["id"], c["x"], c["y"], c["x"] + c["width"], c["y"] + c["height"]))
        sql = c.get("dataSource", {}).get("sqlConfig", {})
        for binding in sql.get("parameterBindings", []):
            if binding["variableKey"] not in declared:
                found.append(f"{c['id']} binds undeclared {binding['variableKey']}")
        used = {k for k in declared if "{{" + k + "}}" in sql.get("query", "")}
        if sql and used != {b["variableKey"] for b in sql.get("parameterBindings", [])}:
            found.append(f"{c['id']} bindings differ from the variables its query uses")
        if sql and sql["databaseId"] != DB:
            found.append(f"{c['id']} is bound to an environment database")
    for i, a in enumerate(boxes):
        for other in boxes[i + 1:]:
            if a[1] < other[3] and other[1] < a[3] and a[2] < other[4] and other[2] < a[4]:
                found.append(f"{a[0]} overlaps {other[0]}")
    return found


def main() -> int:
    spec = research_contract()
    issues = problems(spec)
    for issue in issues:
        print(f"BUG {spec['id']}: {issue}")
    data = (json.dumps(spec, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    path = OUT / f"{SID}.json"
    path.write_bytes(data)
    sums = OUT / "SHA256SUMS"
    lines = [line for line in sums.read_text(encoding="utf-8").splitlines() if not line.endswith("  " + path.name)]
    lines.append(f"{hashlib.sha256(data).hexdigest()}  {path.name}")
    sums.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{path.name}: {len(spec['components'])} components, {sum(1 for c in spec['components'] if c.get('dataSource'))} SQL")
    return 1 if issues else 0


if __name__ == "__main__":
    sys.exit(main())
