"""Build the four finance screens of S10DC-195/196/197/198 as importable JSON.

Layout and wording follow the Jira mockups: a blue gradient header, filters in the blue header, white cards on a light
background. Only standard components are used, so the same file renders on any front end that has them; the header
gradient is a CSS background on a shape. Every query reads the finance package models (biz_dwd_* / biz_dws_* /
biz_ads_*), and every filter is an optional [[ ... ]] block, so an empty filter means 全部.

Usage: python3 build_finance_screens.py        # writes current/*.json and current/SHA256SUMS
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import hashlib
import json
import sys
from pathlib import Path

HERE = ASSETS / "05-applications/finance"
OUT = HERE / "current"
DB = "{{DATABASE_ID}}"
W, H = 1920, 1080
GUTTER = 20

C = {
    "canvas": "#EEF3F9", "panel": "#FFFFFF", "border": "#DCE4EE", "chip": "#EAF2FD", "chipBorder": "#C9DCF5",
    "header": "linear-gradient(90deg, #2F6FD6 0%, #4A90F0 60%, #5AA0F7 100%)",
    "text": "#1E2833", "muted": "#5A6878", "white": "#FFFFFF", "headerNote": "#E3EEFF",
    "blue": "#3A7BDB", "green": "#2FAE5E", "orange": "#E39A2D", "red": "#D84B4B", "gray": "#9AAAC0", "teal": "#2A9D8F",
    "tableHead": "#DCE6F2", "tableEven": "#F5F8FC", "tableHover": "#EAF1FC", "tableBorder": "#E2E7EE", "tableBody": "#2B3746",
}


# ------------------------------------------------------------------ components
def component(cid, kind, name, x, y, w, h, z, config, sql=None, bindings=(), max_rows=500):
    item = {"id": cid, "type": kind, "name": name, "x": x, "y": y, "width": w, "height": h, "zIndex": z,
            "locked": False, "visible": True, "config": config}
    if sql:
        item["dataSource"] = {"type": "sql", "sqlConfig": {
            "databaseId": DB, "query": sql.strip(), "queryTimeoutSeconds": 30, "maxRows": max_rows,
            "parameterBindings": [{"name": b, "variableKey": b} for b in bindings]}}
    return item


def shape(cid, name, x, y, w, h, fill, border="transparent", width=0, radius=14, z=1):
    return component(cid, "shape", name, x, y, w, h, z, {"shapeType": "rect", "fillColor": fill,
                                                         "borderColor": border, "borderWidth": width, "radius": radius})


def text(cid, name, x, y, w, h, value, size, color, weight="400", align="flex-start", z=10):
    return component(cid, "title", name, x, y, w, h, z, {"text": value, "fontSize": size, "fontWeight": weight,
                                                         "color": color, "textAlign": align})


def header(prefix, title, subtitle, crumb):
    return [shape(f"{prefix}-header-bg", "标题栏背景", GUTTER, 16, W - 2 * GUTTER, 92, C["header"], radius=18),
            text(f"{prefix}-header-title", "大屏标题", 48, 26, 620, 44, title, 30, C["white"], "700"),
            text(f"{prefix}-header-subtitle", "英文副标题", 48, 70, 620, 26, subtitle, 15, C["headerNote"]),
            component(f"{prefix}-header-date", "datetime", "当前日期", 1700, 62, 180, 30, 10,
                      {"color": C["headerNote"], "fontSize": 15, "format": "YYYY-MM-DD", "textAlign": "flex-end"})]


def filter_bar(prefix, filters):
    """Right-aligned header filters; keep query bindings and component IDs stable."""
    items = []
    x = 1684 - sum(spec.get("width", 240) for spec in filters) - 16 * (len(filters) - 1)
    for spec in filters:
        config = {"label": spec["label"], "variableKey": spec["var"], "placeholder": "全部",
                  "labelColor": C["white"], "labelFontSize": 15, "inputBackground": C["chip"],
                  "inputBorderColor": C["chipBorder"], "inputTextColor": C["text"],
                  "optionSourceMode": "data", "dataOptionLabelField": "label", "dataOptionValueField": "value",
                  "dataOptionMax": 200, "optionBackground": C["panel"], "optionTextColor": C["text"]}
        items.append(component(f"{prefix}-filter-{spec['var']}", "filter-select", f"{spec['label']}筛选", x, 24,
                               spec.get("width", 240), 64, 20, config, spec["sql"], spec.get("bindings", ()), 200))
        x += spec.get("width", 240) + 16
    return items


def card(prefix, key, title, unit, sql, bindings, x, y, w, h, accent, caption, definition, source, precision=2):
    note = {"displayName": title, "definition": definition, "unit": unit, "sourceTable": source,
            "frequency": "随财务数据批次刷新"}
    return [shape(f"{prefix}-kpi-{key}-bg", f"{title}卡片", x, y, w, h, C["panel"], C["border"], 1),
            text(f"{prefix}-kpi-{key}-dot", f"{title}标记", x + w - 140, y + 10, 120, 32, "●", 18, accent, "400", "flex-end", z=5),
            component(f"{prefix}-kpi-{key}", "number-card", title, x + 8, y + 8, w - 16, h - 44, 20, {
                "title": title, "value": 0, "suffix": unit, "precision": precision, "titleFontSize": 16,
                "valueFontSize": 34, "titleColor": C["text"], "valueColor": C["text"], "backgroundColor": "transparent",
                "valueField": "value", "metricNote": note}, sql, bindings),
            text(f"{prefix}-kpi-{key}-caption", f"{title}说明", x + 20, y + h - 34, w - 40, 24, caption, 13, accent, "600")]


def section(cid, title, x, y, w, h):
    """White card with a heading; content box is (x + 16, y + 52, w - 32, h - 64)."""
    return [shape(f"{cid}-panel", f"{title}背景", x, y, w, h, C["panel"], C["border"], 1),
            text(f"{cid}-title", f"{title}标题", x + 20, y + 14, w - 40, 30, title, 19, C["text"], "700")]


def inside(x, y, w, h):
    return x + 16, y + 52, w - 32, h - 64


def bar(cid, name, box, sql, bindings, x_field, series, colors, **extra):
    config = {"title": "", "titleFontSize": 0, "xAxisField": x_field,
              "series": [{"name": n, "field": f} for n, f in series], "seriesColors": colors,
              "legend": {"show": len(series) > 1, "color": C["muted"]}, "legendFontSize": 13, "axisFontSize": 13,
              "axisLabelColor": C["muted"], "seriesLabelPosition": "top", "chartPaddingTop": 40,
              "chartPaddingBottom": 28, "chartPaddingLeft": 12, "chartPaddingRight": 20, "stackMode": "off",
              "horizontal": False, "xAxisLabelRotate": 0, **extra}
    return component(cid, "bar-chart", name, *box, 20, config, sql, bindings)


def radar(cid, name, box, sql, bindings, dimension, measure, color):
    # Placeholder axes until the query returns: ECharts throws on an empty radar indicator list.
    config = {"title": "", "titleFontSize": 0, "indicator": [{"name": "—", "max": 1}] * 3, "data": [0, 0, 0],
              "seriesColors": [color], "valueSuffix": "%",
              "legend": {"show": False}, "_fieldMapping": {"dimension": dimension, "measures": [measure]}}
    return component(cid, "radar-chart", name, *box, 20, config, sql, bindings)


def table(cid, name, box, sql, bindings, columns, font=14):
    config = {"title": "", "titleFontSize": 0, "showHeader": True, "freezeHeader": True, "enableSort": False,
              "autoPageSize": True, "fontSize": font, "headerFontSize": font, "minColumnWidth": 48,
              "headerBackground": C["tableHead"], "headerColor": C["text"], "bodyColor": C["tableBody"],
              "backgroundColor": C["panel"], "bodyBackground": C["panel"], "oddRowBackground": C["panel"],
              "evenRowBackground": C["tableEven"], "stripeColor": C["tableEven"], "rowHoverBackground": C["tableHover"],
              "borderColor": C["tableBorder"],
              "columns": [{"source": c[0], "alias": c[0], "align": c[1], **({"width": c[2]} if len(c) > 2 else {})}
                          for c in columns]}
    return component(cid, "table", name, *box, 20, config, sql, bindings)


def screen(sid, name, description, variables, components):
    return {"schemaVersion": 2, "id": sid, "name": name, "description": description, "classification": "INTERNAL",
            "width": W, "height": H, "backgroundColor": C["canvas"], "theme": "glacier",
            "globalVariables": variables, "components": components}


def variable(key, label, depends=None):
    item = {"key": key, "label": label, "type": "string", "defaultValue": ""}
    if depends:
        item["dependsOn"] = depends
    return item


def money(expr):
    return f"TO_CHAR({expr}, 'FM999,999,999,990.00')"


MAJOR_OPTIONS = "SELECT '重大项目' AS label, 'true' AS value UNION ALL SELECT '一般项目', 'false'"


# ------------------------------------------------------------------ S10DC-195 预算执行看板
BUDGET = "public.biz_dwd_budget"
BUDGET_WHERE = ("WHERE 1=1 [[ AND d.project_no = {{projectNo}} ]] [[ AND d.dept_name = {{filterDept}} ]] "
                "[[ AND d.is_major_project = CAST({{filterMajor}} AS BOOLEAN) ]]")


def budget_execution():
    b = ["projectNo", "filterDept", "filterMajor"]
    p = "fb"
    c = header(p, "预算执行看板", "Budget execution dashboard", "BI数据平台 / 项目预算控制")
    c += filter_bar(p, [
        {"label": "项目号", "var": "projectNo", "bindings": ["filterDept"],
         "sql": f"SELECT DISTINCT d.project_no AS label, d.project_no AS value FROM {BUDGET} d "
                "WHERE d.project_no IS NOT NULL [[ AND d.dept_name = {{filterDept}} ]] ORDER BY 1"},
        {"label": "科室", "var": "filterDept",
         "sql": f"SELECT DISTINCT d.dept_name AS label, d.dept_name AS value FROM {BUDGET} d WHERE d.dept_name IS NOT NULL ORDER BY 1"},
        {"label": "重大项目", "var": "filterMajor", "sql": MAJOR_OPTIONS}])
    kpi_w, y, h = (W - 2 * GUTTER - 2 * 16) // 3, 208, 132
    kpis = [
        ("budget", "预算总额", "万元", f"SELECT COALESCE(SUM(d.total_budget), 0) AS value FROM {BUDGET} d {BUDGET_WHERE}",
         C["blue"], "全部预算明细的总预算合计", "Σ 总预算"),
        ("executed", "已执行金额", "万元", f"SELECT COALESCE(SUM(d.book_cost), 0) AS value FROM {BUDGET} d {BUDGET_WHERE}",
         C["green"], "按账面成本统计", "Σ 账面成本"),
        ("rate", "预算执行率", "%", f"SELECT CASE WHEN COALESCE(SUM(d.total_budget), 0) = 0 THEN 0 "
         f"ELSE ROUND(SUM(d.book_cost) / SUM(d.total_budget) * 100, 2) END AS value FROM {BUDGET} d {BUDGET_WHERE}",
         C["orange"], "账面成本 ÷ 总预算", "Σ 账面成本 ÷ Σ 总预算 × 100"),
    ]
    for i, (key, title, unit, sql, accent, caption, definition) in enumerate(kpis):
        c += card(p, key, title, unit, sql, b, GUTTER + i * (kpi_w + 16), y, kpi_w, h, accent, caption, definition, BUDGET)

    top, bottom = 356, H - 16
    left = (GUTTER, top, 600, bottom - top)
    c += section("fb-major", "各项目预算执行（重大项目，%）", *left)
    major = ("SELECT p.project_no, COALESCE(p.time_progress_rate, 0) AS time_progress_rate, "
             "COALESCE(p.execution_rate, 0) AS execution_rate FROM public.biz_ads_budget_project_progress p "
             "WHERE p.is_major_project [[ AND p.project_no = {{projectNo}} ]] "
             "[[ AND EXISTS (SELECT 1 FROM public.biz_dwd_budget b WHERE b.project_no = p.project_no AND b.dept_name = {{filterDept}}) ]] "
             "[[ AND p.is_major_project = CAST({{filterMajor}} AS BOOLEAN) ]] ORDER BY p.project_no DESC")
    c.append(bar("fb-chart-major", "各项目预算执行（重大项目）", inside(*left), major, b, "project_no",
                 [("序时进度", "time_progress_rate"), ("预算执行率", "execution_rate")], [C["gray"], C["blue"]],
                 horizontal=True, seriesLabelPosition="right", legend={"show": True, "color": C["muted"], "position": "top"}))

    mid_x, mid_w = GUTTER + 600 + 16, 640
    dept = (mid_x, top, mid_w, 330)
    c += section("fb-dept", "各科室预算执行率（%）", *dept)
    dept_sql = (f"SELECT COALESCE(d.dept_name, '未分配') AS dept_name, CASE WHEN SUM(d.total_budget) = 0 THEN 0 "
                f"ELSE ROUND(SUM(d.book_cost) / SUM(d.total_budget) * 100, 2) END AS execution_rate FROM {BUDGET} d "
                f"{BUDGET_WHERE} GROUP BY COALESCE(d.dept_name, '未分配') ORDER BY execution_rate DESC")
    c.append(bar("fb-chart-dept", "各科室预算执行率", inside(*dept), dept_sql, b, "dept_name",
                 [("执行率", "execution_rate")], [C["orange"]]))

    low = (mid_x, top + 330 + 16, mid_w, bottom - top - 330 - 16)
    c += section("fb-low", "项目执行率（倒数10，万元）", *low)
    low_sql = (f"SELECT d.project_no, SUM(d.total_budget) AS total_budget, SUM(d.book_cost) AS book_cost, "
               f"SUM(d.remaining_budget) AS remaining_budget FROM {BUDGET} d {BUDGET_WHERE} GROUP BY d.project_no "
               "ORDER BY CASE WHEN SUM(d.total_budget) = 0 THEN 0 ELSE SUM(d.book_cost) / SUM(d.total_budget) END, "
               "d.project_no LIMIT 10")
    c.append(bar("fb-chart-low", "项目执行率倒数10", inside(*low), low_sql, b, "project_no",
                 [("预算金额", "total_budget"), ("已执行", "book_cost"), ("剩余", "remaining_budget")],
                 [C["gray"], C["blue"], C["green"]], seriesLabelPosition="none", xAxisLabelRotate=45))

    right = (mid_x + mid_w + 16, top, W - GUTTER - (mid_x + mid_w + 16), bottom - top)
    c += section("fb-detail", "预算执行明细列表", *right)
    detail = (f'SELECT d.project_no AS "项目号", d.budget_no AS "预算编号", d.dept_name AS "科室", '
              f'{money("d.total_budget")} AS "预算金额(万)", COALESCE(d.execution_rate, 0) AS "执行率%" FROM {BUDGET} d '
              f"{BUDGET_WHERE} ORDER BY d.project_no, d.budget_no")
    c.append(table("fb-detail-table", "预算执行明细", inside(*right), detail, b, [
        ("项目号", "left", 116), ("预算编号", "left", 176), ("科室", "left", 76), ("预算金额(万)", "right", 112),
        ("执行率%", "right", 88)]))
    return screen("s10-fin-budget-execution", "预算执行看板",
                  "S10DC-195：预算总额、已执行、执行率；重大项目序时进度与执行率；科室执行率；执行率倒数 10 项目；明细。金额万元。",
                  [variable("projectNo", "项目号", "filterDept"), variable("filterDept", "科室"), variable("filterMajor", "重大项目")], c)


# ------------------------------------------------------------------ S10DC-196 科研项目经费
FUND = "public.biz_ads_research_fund_status"
FUND_WHERE = ("WHERE 1=1 [[ AND d.dept_name = {{filterDept}} ]] "
              "[[ AND d.is_major_project = CAST({{filterMajor}} AS BOOLEAN) ]] "
              "[[ AND d.cycle_start_date <= MAKE_DATE(CAST({{filterYear}} AS INTEGER), 12, 31) "
              "AND d.cycle_end_date >= MAKE_DATE(CAST({{filterYear}} AS INTEGER), 1, 1) ]]")


def research_fund():
    b = ["filterYear", "filterDept", "filterMajor"]
    p = "fr"
    c = header(p, "科研项目经费大屏", "Project fund dashboard", "BI数据平台 / 项目预算控制")
    years = ("SELECT y::text AS label, y::text AS value FROM (SELECT DISTINCT GENERATE_SERIES("
             f"EXTRACT(YEAR FROM d.cycle_start_date)::int, EXTRACT(YEAR FROM d.cycle_end_date)::int) AS y FROM {FUND} d "
             "WHERE d.cycle_start_date IS NOT NULL AND d.cycle_end_date IS NOT NULL) years ORDER BY y DESC")
    c += filter_bar(p, [
        {"label": "研制周期", "var": "filterYear", "sql": years},
        {"label": "研究室", "var": "filterDept",
         "sql": f"SELECT DISTINCT d.dept_name AS label, d.dept_name AS value FROM {FUND} d WHERE d.dept_name IS NOT NULL ORDER BY 1"},
        {"label": "重大项目", "var": "filterMajor", "sql": MAJOR_OPTIONS}])
    kpis = [
        ("total", "总经费", "COALESCE(SUM(d.total_fund), 0)", C["blue"], "全部项目经费合计", "Σ 总经费"),
        ("spent", "总支出", "COALESCE(SUM(d.total_spent), 0)", C["orange"], "按总支出统计", "Σ 总支出"),
        ("remaining", "剩余经费", "COALESCE(SUM(GREATEST(d.remaining_fund, 0)), 0)", C["green"], "仅汇总正余额项目",
         "Σ max(总经费 − 总支出, 0)，超支项目不抵减"),
        ("arrears", "已结题欠拨经费", "COALESCE(SUM(d.arrears_fund) FILTER (WHERE d.project_phase_code = 'CLOSED_PRIOR_YEAR'), 0)",
         C["red"], "截止上一年度结题项目", "研制结束早于本年 1 月 1 日的项目，Σ 欠拨费用"),
        ("received", "已收款", "COALESCE(SUM(d.received_fund), 0)", C["blue"], "累计收款合计", "Σ 累计收款"),
        ("pending", "待收经费", "COALESCE(SUM(d.pending_receipt), 0)", C["orange"], "总经费 − 累计收款", "Σ max(总经费 − 累计收款, 0)"),
    ]
    kpi_w = (W - 2 * GUTTER - 5 * 16) // 6
    for i, (key, title, expr, accent, caption, definition) in enumerate(kpis):
        c += card(p, key, title, "万元", f"SELECT {expr} AS value FROM {FUND} d {FUND_WHERE}", b,
                  GUTTER + i * (kpi_w + 16), 208, kpi_w, 132, accent, caption, definition, FUND)

    top, split, bottom = 356, 702, H - 16
    radar_box = (GUTTER, top, 520, split - top)
    c += section("fr-channel", "经费渠道雷达图（总经费占比，%）", *radar_box)
    channel = (f"WITH ch AS (SELECT COALESCE(d.channel, '未填写') AS channel, COALESCE(SUM(d.total_fund), 0) AS total_fund FROM {FUND} d "
               f"{FUND_WHERE} GROUP BY COALESCE(d.channel, '未填写')) "
               "SELECT ch.channel, ROUND(COALESCE(100.0 * ch.total_fund / NULLIF(SUM(ch.total_fund) OVER (), 0), 0), 2) "
               "AS fund_share_pct, 100 AS max FROM ch ORDER BY ch.channel")
    c.append(radar("fr-chart-channel", "各渠道总经费占比", inside(*radar_box), channel, b, "channel", "fund_share_pct", C["blue"]))

    major_box = (GUTTER + 520 + 16, top, 820, split - top)
    c += section("fr-major", "项目经费与执行（重大项目，万元）", *major_box)
    major = (f"SELECT d.project_model, d.total_fund, d.total_spent, d.remaining_fund FROM {FUND} d {FUND_WHERE} "
             "AND d.is_major_project ORDER BY d.total_fund DESC, d.project_model")
    c.append(bar("fr-chart-major", "项目经费与执行（重大项目）", inside(*major_box), major, b, "project_model",
                 [("总经费", "total_fund"), ("总支出", "total_spent"), ("剩余经费", "remaining_fund")],
                 [C["gray"], C["blue"], C["teal"]], seriesLabelPosition="none"))

    right_x = GUTTER + 520 + 16 + 820 + 16
    arrears_box = (right_x, top, W - GUTTER - right_x, bottom - top)
    c += section("fr-arrears", "截止上一年度结题项目欠拨经费明细", *arrears_box)
    arrears = (f'SELECT d.project_model AS "项目型号", {money("d.arrears_fund")} AS "欠拨金额(万)", '
               f'd.client_unit AS "甲方单位", TO_CHAR(d.cycle_end_date, \'YYYY-MM\') AS "研制结束" FROM {FUND} d {FUND_WHERE} '
               "AND d.project_phase_code = 'CLOSED_PRIOR_YEAR' AND COALESCE(d.arrears_fund, 0) > 0 "
               "ORDER BY d.arrears_fund DESC, d.project_model")
    c.append(table("fr-arrears-table", "欠拨经费明细", inside(*arrears_box), arrears, b, [
        ("项目型号", "left", 120), ("欠拨金额(万)", "right", 110), ("甲方单位", "left", 120), ("研制结束", "center", 80)]))

    active_box = (GUTTER, split + 16, right_x - 16 - GUTTER, bottom - split - 16)
    c += section("fr-active", "在研项目经费明细（万元）", *active_box)
    active = (f'SELECT d.project_model AS "项目型号", d.dept_name AS "研究室", d.channel AS "渠道", '
              f'TO_CHAR(d.cycle_start_date, \'YYYY.MM\') || \'-\' || TO_CHAR(d.cycle_end_date, \'YYYY.MM\') AS "研制周期", '
              f'{money("d.total_fund")} AS "总经费", {money("d.total_spent")} AS "总支出", '
              f'{money("d.remaining_fund")} AS "剩余经费", {money("d.received_fund")} AS "已收款", '
              f'{money("d.pending_receipt")} AS "待收经费", d.project_attribute AS "项目属性" FROM {FUND} d {FUND_WHERE} '
              "AND d.project_phase_code = 'ACTIVE' ORDER BY d.is_major_project DESC, d.total_fund DESC, d.project_model")
    c.append(table("fr-active-table", "在研项目经费明细", inside(*active_box), active, b, [
        ("项目型号", "left", 110), ("研究室", "left", 90), ("渠道", "left", 110), ("研制周期", "center", 140),
        ("总经费", "right", 110), ("总支出", "right", 110), ("剩余经费", "right", 110), ("已收款", "right", 110),
        ("待收经费", "right", 110), ("项目属性", "center", 96)]))
    return screen("s10-fin-research-fund", "科研项目经费大屏",
                  "S10DC-196：总经费、总支出、剩余、已结题欠拨、已收款、待收；渠道雷达；重大项目经费；欠拨明细；在研明细。金额万元，项目阶段按研制周期推算。",
                  [variable("filterYear", "研制周期"), variable("filterDept", "研究室"), variable("filterMajor", "重大项目")], c)


# ------------------------------------------------------------------ S10DC-197 辅助余额-个人维度
PERSONAL = "public.biz_dwd_aux_balance_personal"
PERSONAL_WHERE = ("WHERE 1=1 [[ AND d.employee_dept = {{filterDept}} ]] [[ AND d.employee_name = {{filterEmployee}} ]] "
                  "[[ AND d.subject_category_short_label = {{filterSubject}} ]]")


def personal_balance():
    b = ["filterDept", "filterEmployee", "filterSubject"]
    p = "fp"
    c = header(p, "辅助余额表_个人维度", "Auxiliary balance dashboard · personal dimension", "BI数据平台 / 个人往来分析")
    c += filter_bar(p, [
        {"label": "部门", "var": "filterDept",
         "sql": f"SELECT DISTINCT d.employee_dept AS label, d.employee_dept AS value FROM {PERSONAL} d WHERE d.employee_dept IS NOT NULL ORDER BY 1"},
        {"label": "职工", "var": "filterEmployee", "bindings": ["filterDept"],
         "sql": f"SELECT DISTINCT d.employee_name AS label, d.employee_name AS value FROM {PERSONAL} d "
                "WHERE d.employee_name IS NOT NULL [[ AND d.employee_dept = {{filterDept}} ]] ORDER BY 1"},
        {"label": "科目", "var": "filterSubject",
         "sql": "SELECT short_label AS label, short_label AS value FROM public.dim_personal_subject_category ORDER BY sort_order"}])

    chart_box = (GUTTER, 208, W - 2 * GUTTER, 420)
    c += section("fp-dept", "各科室借贷柱状图（元）", *chart_box)
    dept = (f"SELECT COALESCE(d.employee_dept, '未分配') AS employee_dept, SUM(d.debit_balance) AS debit_total, "
            f"SUM(d.credit_balance) AS credit_total, SUM(d.balance) AS net_balance FROM {PERSONAL} d {PERSONAL_WHERE} "
            "GROUP BY COALESCE(d.employee_dept, '未分配') ORDER BY debit_total DESC, employee_dept")
    c.append(bar("fp-chart-dept", "各科室借贷柱状图", inside(*chart_box), dept, b, "employee_dept",
                 [("借方余额（个人欠款）", "debit_total"), ("贷方余额（应付个人）", "credit_total"), ("净余额", "net_balance")],
                 [C["blue"], C["green"], C["orange"]]))

    table_box = (GUTTER, 644, W - 2 * GUTTER, H - 16 - 644)
    c += section("fp-detail", "个人借贷明细", *table_box)
    detail = (f"WITH person AS (SELECT d.employee_name, d.employee_dept, SUM(d.debit_balance) AS debit_total, "
              f"SUM(d.credit_balance) AS credit_total, SUM(d.balance) AS net_balance, "
              f"(ARRAY_AGG(d.attention_label ORDER BY d.attention_sort))[1] AS attention, "
              f"(ARRAY_AGG(d.attention_code ORDER BY d.attention_sort))[1] AS attention_code FROM {PERSONAL} d {PERSONAL_WHERE} "
              "GROUP BY d.employee_name, d.employee_dept) "
              f'SELECT employee_name AS "职工姓名", employee_dept AS "部门名称", {money("debit_total")} AS "借方余额(元)", '
              f'{money("credit_total")} AS "贷方余额(元)", {money("net_balance")} AS "净余额(元)", '
              # Subjects are not netted (a loan is still a loan); when the unit also owes the employee, say so for review.
              "attention || CASE WHEN attention_code IN ('LARGE_LOAN', 'OUTSTANDING') AND credit_total > 0 "
              f"THEN '；单位另欠' || {money('credit_total')} || '元，可核对抵扣' ELSE '' END AS \"财务关注\" "
              "FROM person ORDER BY debit_total DESC, net_balance, employee_name")
    c.append(table("fp-detail-table", "个人借贷明细", inside(*table_box), detail, b, [
        # source/alias columns take numeric widths as percentages
        ("职工姓名", "center", 10), ("部门名称", "center", 11), ("借方余额(元)", "right", 12), ("贷方余额(元)", "right", 12),
        ("净余额(元)", "right", 12), ("财务关注", "left", 43)], font=15))
    return screen("s10-fin-personal-balance", "辅助余额表_个人维度",
                  "S10DC-197：按科室的借方/贷方/净余额；个人借贷明细与财务关注。金额元，正余额为借方、负余额为贷方。"
                  "不同科目不轧差；借款待还且单位另欠该职工时，财务关注附注应付金额供核对抵扣。",
                  [variable("filterDept", "部门"), variable("filterEmployee", "职工", "filterDept"), variable("filterSubject", "科目")], c)


# ------------------------------------------------------------------ S10DC-198 辅助余额-合同维度
CONTRACT = "public.biz_dwd_contract_balance"
CONTRACT_WHERE = ("WHERE 1=1 [[ AND d.dept_name = {{filterDept}} ]] [[ AND d.expense_category = {{filterCategory}} ]] "
                  "[[ AND d.contract_status = {{filterStatus}} ]]")


def contract_balance():
    b = ["filterDept", "filterCategory", "filterStatus"]
    p = "fc"
    c = header(p, "辅助余额表_合同维度", "Auxiliary balance dashboard · contract dimension", "BI数据平台 / 财务分析中心")
    c += filter_bar(p, [
        {"label": "部门", "var": "filterDept",
         "sql": f"SELECT DISTINCT d.dept_name AS label, d.dept_name AS value FROM {CONTRACT} d WHERE d.dept_name IS NOT NULL ORDER BY 1"},
        {"label": "费用类别", "var": "filterCategory",
         "sql": f"SELECT DISTINCT d.expense_category AS label, d.expense_category AS value FROM {CONTRACT} d "
                "WHERE d.expense_category IS NOT NULL ORDER BY 1"},
        {"label": "合同状态", "var": "filterStatus",
         "sql": f"SELECT DISTINCT d.contract_status AS label, d.contract_status AS value FROM {CONTRACT} d ORDER BY 1"}])

    chart_box = (GUTTER, 208, W - 2 * GUTTER, 420)
    c += section("fc-dept", "科室余额汇总（元）", *chart_box)
    dept = (f"SELECT COALESCE(d.dept_name, '未分配') AS dept_name, "
            "COALESCE(SUM(d.balance) FILTER (WHERE d.balance_type_code = 'PREPAID'), 0) AS prepaid_balance, "
            "COALESCE(SUM(d.balance) FILTER (WHERE d.balance_type_code = 'PAYABLE'), 0) AS payable_balance "
            f"FROM {CONTRACT} d {CONTRACT_WHERE} AND d.balance_type_code IN ('PREPAID', 'PAYABLE') "
            "GROUP BY COALESCE(d.dept_name, '未分配') ORDER BY dept_name")
    c.append(bar("fc-chart-dept", "科室余额汇总", inside(*chart_box), dept, b, "dept_name",
                 [("预付", "prepaid_balance"), ("应付", "payable_balance")], [C["blue"], C["green"]]))

    table_box = (GUTTER, 644, W - 2 * GUTTER, H - 16 - 644)
    c += section("fc-detail", "辅助余额明细", *table_box)
    detail = (f'SELECT d.subject_code AS "科目编号", d.subject_name AS "科目名称", d.dept_name AS "部门名称", '
              f'COALESCE(d.contract_name, \'—\') AS "合同名称", d.contract_status AS "合同状态", '
              f'{money("d.balance")} AS "余额(元)" FROM {CONTRACT} d {CONTRACT_WHERE} '
              "ORDER BY d.subject_code, d.balance DESC, d.dept_name")
    c.append(table("fc-detail-table", "辅助余额明细", inside(*table_box), detail, b, [
        ("科目编号", "center"), ("科目名称", "center"), ("部门名称", "center"), ("合同名称", "center"),
        ("合同状态", "center"), ("余额(元)", "right")], font=15))
    return screen("s10-fin-contract-balance", "辅助余额表_合同维度",
                  "S10DC-198：各科室预付（科目 1 开头）与应付（科目 2 开头）余额；辅助余额明细。金额元。",
                  [variable("filterDept", "部门"), variable("filterCategory", "费用类别"), variable("filterStatus", "合同状态")], c)


# ------------------------------------------------------------------ checks and output
def problems(spec: dict) -> list[str]:
    """Components stay on the canvas, section cards do not overlap, ids are unique, filters are declared."""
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
        if sql and sql["databaseId"] != DB:
            found.append(f"{c['id']} is bound to an environment database")
    for i, a in enumerate(boxes):
        for other in boxes[i + 1:]:
            if a[1] < other[3] and other[1] < a[3] and a[2] < other[4] and other[2] < a[4]:
                found.append(f"{a[0]} overlaps {other[0]}")
    return found


SCREENS = (budget_execution, research_fund, personal_balance, contract_balance)


def main() -> int:
    OUT.mkdir(exist_ok=True)
    sums, failed = [], False
    for build in SCREENS:
        spec = build()
        for problem in problems(spec):
            failed = True
            print(f"BUG {spec['id']}: {problem}")
        data = (json.dumps(spec, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        path = OUT / f"{spec['id']}.json"
        path.write_bytes(data)
        sums.append(f"{hashlib.sha256(data).hexdigest()}  {path.name}")
        print(f"{path.name}: {len(spec['components'])} components, {sum(1 for c in spec['components'] if c.get('dataSource'))} SQL")
    (OUT / "SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="utf-8")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
