"""Build the first importable finance screens in the 浅灰商务 scheme from the built-in finance templates.

The four templates in screenTemplates.ts (fin-own-fund, fin-project-fund, fin-auxiliary-balance,
fin-personal-balance) are editor templates only: their finance-kit plugin hard-codes a blue header and colours, and
v2.2.3 drops their SQL when a screen is created from them. These screens keep the templates' metrics and SQL but use
standard components laid out like the EQP screen, so colours come from the scheme and the same file imports on
v2.2.3 and 06patch. SQL differs from the templates in four places, each checked against the 20261020-r2 finance
package built from the fixture rows:

- own fund: the total row is fund_category_code 'ALL', not '全部', so every KPI and the trend were empty;
- own fund: an empty year now means the latest year in the data instead of a CAST error;
- auxiliary balance: the detail table sorted the formatted text ('92,000.00' above '432,000.00');
- auxiliary balance: the contract count used a variable-free [[ ]] block, now a plain condition.

Usage: python3 build_finance_screens.py
"""
from __future__ import annotations

import hashlib
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from build_theme_demos import SCHEMES  # noqa: E402

S = next(s for s in SCHEMES if s["slug"] == "4-light")
PIE = [S["normal"], "#239B6B", "#D99A1E", "#7A8EA8", "#8B6FD6", S["high"], "#4FA3C7", "#B7C3D1"]
DB = "{{DATABASE_ID}}"
W, H = 1920, 1080


def component(cid, kind, name, x, y, w, h, z, config, sql=None, bindings=(), max_rows=500):
    item = {"id": cid, "type": kind, "name": name, "x": x, "y": y, "width": w, "height": h, "zIndex": z,
            "locked": False, "visible": True, "config": config}
    if sql:
        item["dataSource"] = {"type": "sql", "sqlConfig": {
            "databaseId": DB, "query": sql.strip(), "queryTimeoutSeconds": 30, "maxRows": max_rows,
            "parameterBindings": [{"name": b, "variableKey": b} for b in bindings]}}
    return item


def shape(cid, name, x, y, w, h, fill, border="transparent", width=0, radius=18, z=1):
    return component(cid, "shape", name, x, y, w, h, z, {"shapeType": "rect", "fillColor": fill,
                                                         "borderColor": border, "borderWidth": width, "radius": radius})


def text(cid, name, x, y, w, h, value, size, color, weight="400", z=10):
    return component(cid, "title", name, x, y, w, h, z, {"text": value, "fontSize": size, "fontWeight": weight,
                                                         "color": color, "textAlign": "flex-start"})


def panel(cid, title, x, y, w, h):
    """A white card with its heading; content goes at (x + 16, y + 56)."""
    return [shape(f"{cid}-panel", f"{title}背景", x, y, w, h, S["panel"], S["border"], 1),
            text(f"{cid}-title", f"{title}标题", x + 20, y + 18, w - 40, 28, title, 20, S["text"], "700")]


def header(prefix, title, note, filters):
    items = [shape(f"{prefix}-header-bg", "头部背景", 0, 0, W, 100, S["header"], radius=0),
             text(f"{prefix}-header-title", "大屏标题", 44, 24, 860, 42, title, 32, S["text"], "700"),
             text(f"{prefix}-header-note", "口径说明", 44, 70, 900, 26, note, 16, S["muted"]),
             component(f"{prefix}-header-time", "datetime", "当前时间", 1644, 28, 240, 36, 10,
                       {"color": S["text"], "fontSize": 17, "format": "YYYY-MM-DD HH:mm"})]
    x = 1628
    for spec in reversed(filters):
        x -= spec["width"]
        items.append(filter_component(prefix, spec, x))
        x -= 16
    return items


def filter_component(prefix, spec, x):
    common = {"label": spec["label"], "variableKey": spec["var"], "labelColor": S["muted"], "labelFontSize": 16,
              "inputBackground": S["input"], "inputBorderColor": S["inputBorder"], "inputTextColor": S["text"],
              "placeholder": spec["placeholder"]}
    if spec.get("sql") is None:
        return component(f"{prefix}-filter-{spec['var']}", "filter-input", f"{spec['label']}筛选", x, 20,
                         spec["width"], 64, 20, {**common, "debounceMs": 500})
    config = {**common, "optionSourceMode": "data", "dataOptionLabelField": "label", "dataOptionValueField": "value",
              "dataOptionMax": 200, "optionBackground": S["panel"], "optionTextColor": S["text"]}
    return component(f"{prefix}-filter-{spec['var']}", "filter-select", f"{spec['label']}筛选", x, 20,
                     spec["width"], 64, 20, config, spec["sql"], spec.get("bindings", ()), 200)


def kpis(prefix, cards, bindings, source):
    """KPI band: one panel with evenly spaced number cards."""
    items = [shape(f"{prefix}-kpi-panel", "指标面板", 36, 116, 1848, 136, S["panel"], S["border"], 1)]
    gap, inner = 14, 1832
    width = (inner - gap * (len(cards) - 1)) // len(cards)
    for i, card in enumerate(cards):
        note = {"displayName": card["title"], "definition": card["definition"], "unit": card["unit"],
                "sourceTable": card.get("source", source), "frequency": "随财务数据批次刷新"}
        config = {"title": card["title"], "value": 0, "suffix": card["unit"], "precision": card["precision"],
                  "titleFontSize": 17, "valueFontSize": 34, "titleColor": S["muted"],
                  "valueColor": S["alert"] if card.get("alert") else S["value"], "backgroundColor": "transparent",
                  "valueField": "value", "metricNote": note}
        items.append(component(f"{prefix}-kpi-{card['key']}", "number-card", card["title"], 44 + i * (width + gap),
                               124, width, 120, 20, config, card["sql"], bindings))
    return items


def axis_chart(cid, kind, name, x, y, w, h, sql, bindings, x_field, series, colors, **extra):
    config = {"title": "", "titleFontSize": 0, "xAxisField": x_field,
              "series": [{"name": n, "field": f} for n, f in series], "seriesColors": colors,
              "legend": {"show": len(series) > 1, "color": S["muted"]}, "legendFontSize": 13, "axisFontSize": 13,
              "axisLabelColor": S["muted"], "seriesLabelPosition": "none", "chartPaddingTop": 36,
              "chartPaddingBottom": 28, "chartPaddingLeft": 12, "chartPaddingRight": 16, **extra}
    return component(cid, kind, name, x, y, w, h, 20, config, sql, bindings)


def pie(cid, name, x, y, w, h, sql, bindings, name_field, value_field, colors=PIE, many=False):
    """many: more slices than outside labels can hold; the legend moves right and shares go to the tooltip."""
    legend = {"show": True, "color": S["muted"], **({"position": "right"} if many else {})}
    config = {"title": "", "titleFontSize": 0, "nameField": name_field, "valueField": value_field,
              "seriesColors": colors, "legend": legend, "legendFontSize": 13,
              "seriesLabelPosition": "none" if many else "auto",
              # Otherwise a compact canvas moves a side legend back to the top and pages it.
              **({"autoLegendAvoid": False} if many else {})}
    return component(cid, "pie-chart", name, x, y, w, h, 20, config, sql, bindings)


def table(cid, name, x, y, w, h, sql, bindings, columns):
    config = {"title": "", "titleFontSize": 0, "showHeader": True, "freezeHeader": True, "enableSort": False,
              "autoPageSize": True, "fontSize": 15, "headerFontSize": 15, "minColumnWidth": 48,
              "headerBackground": S["raised"], "headerColor": S["text"], "bodyColor": S["tableBody"],
              "backgroundColor": S["panel"], "bodyBackground": S["panel"], "oddRowBackground": S["panel"],
              "evenRowBackground": S["tableEven"], "stripeColor": S["tableEven"],
              "rowHoverBackground": S["tableHover"], "borderColor": S["tableBorder"],
              "columns": [{"source": col[0], "alias": col[1], "align": col[2], **({"width": col[3]} if len(col) > 3 else {})}
                          for col in columns]}
    return component(cid, "table", name, x, y, w, h, 20, config, sql, bindings)


def status_table(cid, name, x, y, w, h, sql, bindings, widths=(130, 200)):
    """The template's status grid rows (title / value / hint) as a three-column table.

    Every column gets a width: one left unsized is pushed out of view by the sized ones."""
    wrapped = f'SELECT title AS "关注项", value AS "结果", hint AS "说明" FROM (\n{sql.strip()}\n) status_rows'
    rest = w - widths[0] - widths[1] - 4
    return table(cid, name, x, y, w, h, wrapped, bindings,
                 [("关注项", "关注项", "left", widths[0]), ("结果", "结果", "left", widths[1]), ("说明", "说明", "left", rest)])


ROW = 41  # table header and body rows at 15px


def side_panel(cid, title, x, y, w, h, rows, make_table, lines):
    """Right column of the bottom band: a table of `rows` rows with the screen's notes underneath."""
    table_h = ROW * (rows + 1) + 8
    items = panel(cid, title, x, y, w, h)
    items.append(make_table(x + 16, y + 56, w - 32, table_h))
    items.append(notes(f"{cid}-note-text", x + 16, y + 56 + table_h + 8, w - 32, h - 56 - table_h - 20, lines))
    return items


def notes(cid, x, y, w, h, lines):
    config = {"markdown": "\n".join(f"- {line}" for line in lines), "fontSize": 15, "color": S["muted"],
              "lineHeight": 1.7}
    return component(cid, "markdown-text", "口径说明", x, y, w, h, 20, config)


def screen(sid, name, description, variables, components):
    return {"schemaVersion": 2, "id": sid, "name": name, "description": description, "classification": "INTERNAL",
            "width": W, "height": H, "backgroundColor": S["canvas"], "theme": S["theme"],
            "globalVariables": variables, "components": components}


# Layout shared by the four screens: middle band 268-648, bottom band 664-1056.
MID_Y, MID_H, LOW_Y, LOW_H = 268, 380, 664, 392


def middle(x, w):
    return x, MID_Y, w, MID_H


def inside(x, y, w, h):
    return x + 16, y + 56, w - 32, h - 72


# ---------------------------------------------------------------- 自有资金
OF_TABLE = "public.biz_ads_own_fund_kpi"
YEAR = ("(SELECT COALESCE(MAX(CASE WHEN TRUE [[ AND year_num = CAST({{selectedYear}} AS INTEGER) ]] "
        "THEN year_num END), MAX(year_num)) FROM public.biz_ads_own_fund_kpi)")


def own_fund_kpi(column):
    return f"SELECT {column} AS value FROM {OF_TABLE} WHERE fund_category_code = 'ALL' AND year_num = {YEAR} LIMIT 1"


def own_fund():
    b = ["selectedYear"]
    cards = [
        {"key": "open", "title": "年初余额", "unit": "万元", "precision": 2, "definition": "所选年度全部基金的年初余额",
         "sql": own_fund_kpi("opening_amount")},
        {"key": "increase", "title": "本年预计增加", "unit": "万元", "precision": 2, "definition": "计提与收益转入",
         "sql": own_fund_kpi("increase_amount")},
        {"key": "use", "title": "本年预计使用", "unit": "万元", "precision": 2, "definition": "项目投入与专项使用",
         "sql": own_fund_kpi("usage_amount")},
        {"key": "balance", "title": "年末余额", "unit": "万元", "precision": 2, "definition": "年初余额 + 预计增加 − 预计使用",
         "sql": own_fund_kpi("year_end_balance")},
        {"key": "yoy", "title": "同比增长率", "unit": "%", "precision": 2, "definition": "年末余额较上年年末余额的增长",
         "sql": own_fund_kpi("year_over_year_growth_rate")},
    ]
    trend = f"SELECT year_num::text AS year_label, year_end_balance, usage_amount FROM {OF_TABLE} WHERE fund_category_code = 'ALL' ORDER BY year_num"
    category = (f"SELECT fund_category_label, opening_amount, increase_amount, usage_amount, year_end_balance FROM {OF_TABLE} "
                f"WHERE fund_category_code <> 'ALL' AND year_num = {YEAR} ORDER BY fund_category_sort")
    structure = (f"SELECT fund_category_label, year_end_balance FROM {OF_TABLE} "
                 f"WHERE fund_category_code <> 'ALL' AND year_num = {YEAR} ORDER BY fund_category_sort")
    summary = f"""
WITH selected_year AS (
  SELECT {YEAR} AS year_num
),
summary_rows AS (
  SELECT year_num, fund_category_code, fund_category_sort, fund_category_label, opening_amount, increase_amount,
         usage_amount, derived_balance, year_over_year_growth_rate
  FROM public.biz_dws_own_fund_yearly
  WHERE year_num = (SELECT year_num FROM selected_year)
  UNION ALL
  SELECT year_num, fund_category_code, fund_category_sort, fund_category_label, opening_amount, increase_amount,
         usage_amount, derived_balance, year_over_year_growth_rate
  FROM public.biz_dws_own_fund_yearly
  WHERE fund_category_code = 'ALL'
    AND year_num = (SELECT year_num - 1 FROM selected_year)
)
SELECT year_num::text AS year_label,
       fund_category_label,
       TO_CHAR(opening_amount, 'FM999,999,999,990.00') AS opening_amount,
       TO_CHAR(increase_amount, 'FM999,999,999,990.00') AS increase_amount,
       TO_CHAR(usage_amount, 'FM999,999,999,990.00') AS usage_amount,
       TO_CHAR(derived_balance, 'FM999,999,999,990.00') AS derived_balance,
       CASE WHEN year_over_year_growth_rate IS NULL THEN '--'
            ELSE TO_CHAR(year_over_year_growth_rate, 'FM990.00') || '%' END AS year_over_year_growth_rate
FROM summary_rows
ORDER BY CASE WHEN fund_category_code = 'ALL' AND year_num = (SELECT year_num - 1 FROM selected_year) THEN 0 ELSE 1 END,
         year_num, fund_category_sort"""
    status = f"""
WITH current_year AS (
  SELECT * FROM {OF_TABLE} WHERE year_num = {YEAR}
),
total_fund AS (
  SELECT * FROM current_year WHERE fund_category_code = 'ALL'
),
top_category AS (
  SELECT fund_category_label, year_end_balance
  FROM current_year
  WHERE fund_category_code <> 'ALL'
  ORDER BY year_end_balance DESC
  LIMIT 1
)
SELECT '数据完整性' AS title,
       CASE WHEN COALESCE((SELECT is_complete_sources FROM total_fund), FALSE) THEN '完整' ELSE '待核验' END AS value,
       COALESCE((SELECT source_count::text || ' 类来源齐全' FROM total_fund), '暂无数据') AS hint
UNION ALL
SELECT '净增加额',
       COALESCE((SELECT TO_CHAR(year_end_balance - opening_amount, 'FM999,999,999,990.00') || ' 万元' FROM total_fund), '暂无数据'),
       '年末余额较年初余额变化'
UNION ALL
SELECT '使用率',
       COALESCE((SELECT TO_CHAR(usage_rate, 'FM990.00') || '%' FROM total_fund), '暂无数据'),
       '预计使用 ÷ (年初 + 增加)'
UNION ALL
SELECT '主体基金',
       COALESCE((SELECT fund_category_label FROM top_category), '暂无数据'),
       COALESCE((SELECT TO_CHAR(year_end_balance, 'FM999,999,999,990.00') || ' 万元' FROM top_category), '暂无数据')"""
    years = f"SELECT DISTINCT year_num::text AS label, year_num::text AS value FROM {OF_TABLE} ORDER BY 1 DESC"
    p = "of"
    c = header(p, "自有资金表", "金额单位：万元 ｜ 年度留空时显示最新年度 ｜ 年末余额 = 年初余额 + 预计增加 − 预计使用",
               [{"label": "年度", "var": "selectedYear", "width": 200, "placeholder": "最新年度", "sql": years}])
    c += kpis(p, cards, b, OF_TABLE)
    c += panel("of-trend", "年末余额与使用趋势", *middle(36, 600))
    c.append(axis_chart("of-chart-trend", "line-chart", "年末余额与使用趋势", *inside(*middle(36, 600)), trend, b, "year_label",
                        [("年末余额", "year_end_balance"), ("预计使用", "usage_amount")], [S["normal"], S["warn"]],
                        smooth=False, showArea=False, lineWidth=2.5))
    c += panel("of-category", "各基金类别年度变动（万元）", *middle(652, 720))
    c.append(axis_chart("of-chart-category", "bar-chart", "各基金类别年度变动", *inside(*middle(652, 720)), category, b,
                        "fund_category_label",
                        [("年初余额", "opening_amount"), ("预计增加", "increase_amount"), ("预计使用", "usage_amount"),
                         ("年末余额", "year_end_balance")], ["#B7C3D1", "#239B6B", "#D99A1E", S["normal"]],
                        horizontal=False, stackMode="off"))
    c += panel("of-structure", "年末余额构成", *middle(1388, 496))
    c.append(pie("of-chart-structure", "年末余额构成", *inside(*middle(1388, 496)), structure, b,
                 "fund_category_label", "year_end_balance"))
    c += panel("of-summary", "年度基金明细（万元）", 36, LOW_Y, 1224, LOW_H)
    c.append(table("of-summary-table", "年度基金明细", *inside(36, LOW_Y, 1224, LOW_H), summary, b, [
        ("year_label", "年度", "left"), ("fund_category_label", "基金类别", "left"),
        ("opening_amount", "年初余额", "right"), ("increase_amount", "预计增加", "right"),
        ("usage_amount", "预计使用", "right"), ("derived_balance", "年末余额", "right"),
        ("year_over_year_growth_rate", "同比增长率", "right")]))
    c += side_panel("of-status", "年度资金摘要", 1276, LOW_Y, 608, LOW_H, 4,
                    lambda *box: status_table("of-status-table", "年度资金摘要", *box, status, b), [
                        "年末余额 = 年初余额 + 预计增加 − 预计使用。",
                        "同比增长率按上年年末余额计算；明细表第一行是上年全部基金，便于对照。"])
    return screen("s10-fin-own-fund-light", "自有资金表（浅灰商务）", "自有资金：年初、增加、使用、年末余额、同比与基金结构。第一版，浅灰商务配色。",
                  [{"key": "selectedYear", "label": "年度", "type": "string", "defaultValue": ""}], c)


# ---------------------------------------------------------------- 项目经费
PF_KPI = "public.biz_ads_project_fund_kpi"
PF_DWD = "public.biz_dwd_project_fund"


def project_kpi(column):
    return f"SELECT {column} AS value FROM {PF_KPI} WHERE summary_scope = 'all_projects' AND scope_key = 'all' LIMIT 1"


def project_fund():
    cards = [
        {"key": "budget", "title": "总经费", "unit": "万元", "precision": 2, "definition": "全部项目经费合计", "sql": project_kpi("sum_total_fund")},
        {"key": "spent", "title": "总支出", "unit": "万元", "precision": 2, "definition": "直接支出与间接支出合计", "sql": project_kpi("sum_total_spent")},
        {"key": "remaining", "title": "剩余经费", "unit": "万元", "precision": 2, "definition": "只汇总正余额项目", "sql": project_kpi("sum_remaining_fund")},
        {"key": "overspend", "title": "超支金额", "unit": "万元", "precision": 2, "definition": "负余额项目的绝对值合计",
         "source": PF_DWD, "sql": f"SELECT COALESCE(SUM(GREATEST(-remaining_fund, 0)), 0) AS value FROM {PF_DWD}"},
        {"key": "received", "title": "已收款", "unit": "万元", "precision": 2, "definition": "已到账经费合计", "sql": project_kpi("sum_received_fund")},
        {"key": "receivable", "title": "待收经费", "unit": "万元", "precision": 2, "definition": "尚未到账经费合计", "sql": project_kpi("sum_receivable_fund")},
    ]
    budget = f"SELECT project_id, total_fund, total_spent, GREATEST(remaining_fund, 0) AS remaining_positive FROM {PF_DWD} ORDER BY project_id"
    collection = f"SELECT project_id, received_fund, receivable_fund FROM {PF_DWD} ORDER BY receivable_fund DESC, project_id LIMIT 6"
    status = f"""
WITH summary AS (
  SELECT * FROM {PF_KPI} WHERE summary_scope = 'all_projects' AND scope_key = 'all'
),
overspend AS (
  SELECT COUNT(*) FILTER (WHERE remaining_fund < 0) AS overspend_project_count,
         COALESCE(SUM(GREATEST(-remaining_fund, 0)), 0) AS overspend_amount
  FROM {PF_DWD}
)
SELECT '总执行率' AS title,
       COALESCE((SELECT TO_CHAR(overall_total_rate, 'FM990.00') || '%' FROM summary), '暂无数据') AS value,
       '总支出 ÷ 总经费' AS hint
UNION ALL
SELECT '直接成本执行率',
       COALESCE((SELECT TO_CHAR(overall_direct_rate, 'FM990.00') || '%' FROM summary), '暂无数据'),
       '直接支出 ÷ 直接控制数'
UNION ALL
SELECT '待收占比',
       COALESCE((SELECT TO_CHAR(CASE WHEN sum_total_fund = 0 THEN 0 ELSE sum_receivable_fund * 100.0 / sum_total_fund END,
                                'FM990.00') || '%' FROM summary), '暂无数据'),
       '待收经费 ÷ 总经费'
UNION ALL
SELECT '超支项目',
       COALESCE((SELECT overspend_project_count::text || ' 个' FROM overspend), '0 个'),
       COALESCE((SELECT TO_CHAR(overspend_amount, 'FM999,999,999,990.00') || ' 万元' FROM overspend), '0.00 万元')"""
    summary = f"""
SELECT project_id,
       research_dept,
       TO_CHAR(total_fund, 'FM999,999,999,990.00') AS total_fund,
       TO_CHAR(total_spent, 'FM999,999,999,990.00') AS total_spent,
       TO_CHAR(remaining_fund, 'FM999,999,999,990.00') AS remaining_fund,
       TO_CHAR(received_fund, 'FM999,999,999,990.00') AS received_fund,
       TO_CHAR(receivable_fund, 'FM999,999,999,990.00') AS receivable_fund,
       CASE WHEN is_major_project IS true THEN '重大项目'
            WHEN is_major_project IS false THEN '非重大项目'
            ELSE '未标注' END AS project_attr
FROM {PF_DWD}
ORDER BY project_id"""
    ranking = f"""
SELECT project_id,
       TO_CHAR(receivable_fund, 'FM999,999,999,990.00') AS receivable_amount,
       research_dept
FROM {PF_DWD}
ORDER BY receivable_fund DESC, project_id
LIMIT 5"""
    p = "pf"
    c = header(p, "项目经费表", "金额单位：万元 ｜ 全部项目 ｜ 剩余经费只汇总正余额，超支金额单独汇总", [])
    c += kpis(p, cards, [], PF_KPI)
    c += panel("pf-budget", "项目预算与执行（万元）", *middle(36, 740))
    c.append(axis_chart("pf-chart-budget", "bar-chart", "项目预算与执行", *inside(*middle(36, 740)), budget, [], "project_id",
                        [("总经费", "total_fund"), ("总支出", "total_spent"), ("剩余经费", "remaining_positive")],
                        ["#B7C3D1", S["normal"], "#239B6B"], horizontal=False, stackMode="off",
                        xAxisLabelRotate=0, xAxisLabelMaxLength=12, axisFontSize=12))
    c += panel("pf-collection", "收款进度（待收前 6，万元）", *middle(792, 580))
    c.append(axis_chart("pf-chart-collection", "bar-chart", "收款进度", *inside(*middle(792, 580)), collection, [], "project_id",
                        [("已收款", "received_fund"), ("待收经费", "receivable_fund")], [S["normal"], "#D99A1E"],
                        horizontal=False, stackMode="stack", xAxisLabelRotate=0, xAxisLabelMaxLength=12, axisFontSize=12))
    c += panel("pf-status", "执行与回款摘要", *middle(1388, 496))
    c.append(status_table("pf-status-table", "执行与回款摘要", *inside(*middle(1388, 496)), status, [], widths=(140, 100)))
    c += panel("pf-summary", "项目经费明细（万元）", 36, LOW_Y, 1224, LOW_H)
    c.append(table("pf-summary-table", "项目经费明细", *inside(36, LOW_Y, 1224, LOW_H), summary, [], [
        ("project_id", "项目编号", "left"), ("research_dept", "研究室", "left"), ("total_fund", "总经费", "right"),
        ("total_spent", "总支出", "right"), ("remaining_fund", "剩余经费", "right"), ("received_fund", "已收款", "right"),
        ("receivable_fund", "待收经费", "right"), ("project_attr", "项目属性", "center")]))
    c += side_panel("pf-ranking", "待收经费排名（万元）", 1276, LOW_Y, 608, LOW_H, 5,
                    lambda *box: table("pf-ranking-table", "待收经费排名", *box, ranking, [], [
                        ("project_id", "项目编号", "left"), ("receivable_amount", "待收经费", "right"),
                        ("research_dept", "研究室", "left")]), [
                        "剩余经费只汇总正余额项目，超支金额单独汇总负余额的绝对值。",
                        "执行率 = 总支出 ÷ 总经费；不依赖 project_status。"])
    return screen("s10-fin-project-fund-light", "项目经费表（浅灰商务）", "项目经费：预算、支出、剩余、超支与收款。第一版，浅灰商务配色。", [], c)


# ---------------------------------------------------------------- 辅助余额（合同）
AB_WHERE = """WHERE 1 = 1
  [[ AND dept_name = {{filterDept}} ]]
  [[ AND (
    subject_code ILIKE '%' || {{searchText}} || '%'
    OR subject_name ILIKE '%' || {{searchText}} || '%'
    OR COALESCE(contract_name, '') ILIKE '%' || {{searchText}} || '%'
    OR expense_category_label ILIKE '%' || {{searchText}} || '%'
  ) ]]"""
AB = "public.biz_dwd_aux_balance"


def auxiliary_balance():
    b = ["filterDept", "searchText"]
    cards = [
        {"key": "total", "title": "辅助余额合计", "unit": "元", "precision": 2, "definition": "筛选范围内科目余额合计",
         "sql": f"SELECT COALESCE(SUM(balance), 0) AS value FROM {AB}\n{AB_WHERE}"},
        {"key": "subject", "title": "科目数", "unit": "项", "precision": 0, "definition": "去重科目编号数",
         "sql": f"SELECT COUNT(DISTINCT subject_code) AS value FROM {AB}\n{AB_WHERE}"},
        {"key": "contract", "title": "合同数", "unit": "份", "precision": 0, "definition": "有合同的去重合同数，不计“—”占位",
         "sql": f"SELECT COUNT(DISTINCT contract_name_norm) AS value FROM {AB}\n{AB_WHERE}\n  AND has_contract = TRUE"},
        {"key": "dept", "title": "涉及部门", "unit": "个", "precision": 0, "definition": "去重部门数",
         "sql": f"SELECT COUNT(DISTINCT dept_name) AS value FROM {AB}\n{AB_WHERE}"},
    ]
    dept = f"SELECT dept_name, SUM(balance) AS dept_balance FROM {AB}\n{AB_WHERE}\nGROUP BY dept_name ORDER BY dept_balance DESC LIMIT 8"
    structure = (f"SELECT expense_category_label, SUM(balance) AS category_balance FROM {AB}\n{AB_WHERE}\n"
                 "GROUP BY expense_category_label ORDER BY category_balance DESC")
    base = f"WITH base AS (\n  SELECT * FROM {AB}\n{AB_WHERE}\n)"
    ranking = f"""{base}
SELECT contract_name_norm AS contract_name,
       TO_CHAR(SUM(balance), 'FM999,999,999,990.00') AS balance_amount,
       dept_name
FROM base
WHERE has_contract = TRUE
GROUP BY contract_name_norm, dept_name
ORDER BY SUM(balance) DESC
LIMIT 6"""
    summary = f"""{base}
SELECT subject_code,
       subject_name,
       dept_name,
       COALESCE(contract_name_norm, '无合同') AS contract_name,
       TO_CHAR(base.balance, 'FM999,999,999,990.00') AS balance_text
FROM base
ORDER BY base.balance DESC, subject_code"""
    status = f"""{base},
top_dept AS (
  SELECT dept_name, SUM(balance) AS dept_balance FROM base GROUP BY dept_name ORDER BY dept_balance DESC LIMIT 1
),
top_contract AS (
  SELECT contract_name_norm, dept_name, SUM(balance) AS contract_balance
  FROM base WHERE has_contract = TRUE
  GROUP BY contract_name_norm, dept_name ORDER BY contract_balance DESC LIMIT 1
),
no_contract AS (
  SELECT COUNT(DISTINCT subject_code) AS no_contract_subject_count FROM base WHERE COALESCE(has_contract, FALSE) = FALSE
),
top_category AS (
  SELECT expense_category_label, SUM(balance) AS category_balance
  FROM base GROUP BY expense_category_label ORDER BY category_balance DESC LIMIT 1
)
SELECT '最大余额部门' AS title,
       COALESCE((SELECT dept_name FROM top_dept), '暂无数据') AS value,
       COALESCE((SELECT TO_CHAR(dept_balance, 'FM999,999,999,990.00') || ' 元' FROM top_dept), '暂无数据') AS hint
UNION ALL
SELECT '最大合同',
       COALESCE((SELECT contract_name_norm FROM top_contract), '暂无数据'),
       COALESCE((SELECT dept_name || ' / ' || TO_CHAR(contract_balance, 'FM999,999,999,990.00') || ' 元' FROM top_contract), '暂无数据')
UNION ALL
SELECT '无合同科目',
       COALESCE((SELECT no_contract_subject_count::text || ' 项' FROM no_contract), '0 项'),
       '需关注挂账依据'
UNION ALL
SELECT '主要费用类别',
       COALESCE((SELECT expense_category_label FROM top_category), '暂无数据'),
       COALESCE((SELECT TO_CHAR(category_balance, 'FM999,999,999,990.00') || ' 元' FROM top_category), '暂无数据')"""
    depts = f"SELECT DISTINCT dept_name AS label, dept_name AS value FROM {AB} WHERE dept_name IS NOT NULL ORDER BY 1"
    p = "ab"
    c = header(p, "辅助余额（合同维度）", "金额单位：元 ｜ 按部门筛选，按科目、合同或费用类别搜索",
               [{"label": "部门", "var": "filterDept", "width": 220, "placeholder": "全部", "sql": depts},
                {"label": "搜索", "var": "searchText", "width": 240, "placeholder": "科目 / 合同 / 类别"}])
    c += kpis(p, cards, b, AB)
    c += panel("ab-dept", "部门余额分布（元）", *middle(36, 720))
    c.append(axis_chart("ab-chart-dept", "bar-chart", "部门余额分布", *inside(*middle(36, 720)), dept, b, "dept_name",
                        [("余额", "dept_balance")], [S["normal"]], horizontal=False, stackMode="off",
                        xAxisLabelRotate=0, xAxisLabelMaxLength=6))
    c += panel("ab-structure", "费用类别结构", *middle(772, 440))
    c.append(pie("ab-chart-structure", "费用类别结构", *inside(*middle(772, 440)), structure, b,
                 "expense_category_label", "category_balance", many=True))
    c += panel("ab-ranking", "合同余额排名（元）", *middle(1228, 656))
    c.append(table("ab-ranking-table", "合同余额排名", *inside(*middle(1228, 656)), ranking, b, [
        ("contract_name", "合同名称", "left"), ("balance_amount", "余额", "right"), ("dept_name", "部门", "left")]))
    c += panel("ab-summary", "科目余额明细（元）", 36, LOW_Y, 1224, LOW_H)
    c.append(table("ab-summary-table", "科目余额明细", *inside(36, LOW_Y, 1224, LOW_H), summary, b, [
        ("subject_code", "科目编号", "left"), ("subject_name", "科目名称", "left"), ("dept_name", "部门", "left"),
        ("contract_name", "合同名称", "left"), ("balance_text", "余额", "right")]))
    c += side_panel("ab-status", "财务关注点", 1276, LOW_Y, 608, LOW_H, 4,
                    lambda *box: status_table("ab-status-table", "财务关注点", *box, status, b), [
                        "直接展示科目余额，不引入派生指标。",
                        "合同数不统计“—”占位值；无合同科目在关注点中单独提示。"])
    return screen("s10-fin-aux-balance-light", "辅助余额（合同维度·浅灰商务）", "辅助余额（合同维度）：余额、科目、合同、部门与费用结构。第一版，浅灰商务配色。",
                  [{"key": "filterDept", "label": "部门", "type": "string", "defaultValue": ""},
                   {"key": "searchText", "label": "搜索关键词", "type": "string", "defaultValue": ""}], c)


# ---------------------------------------------------------------- 辅助余额（个人）
PB_WHERE = """WHERE 1 = 1
  [[ AND employee_dept = {{filterDept}} ]]
  [[ AND employee_name = {{filterEmployee}} ]]
  [[ AND (
    employee_name ILIKE '%' || {{searchText}} || '%'
    OR employee_dept ILIKE '%' || {{searchText}} || '%'
    OR subject_name ILIKE '%' || {{searchText}} || '%'
  ) ]]"""
PB = "public.biz_dwd_aux_balance_personal"


def personal_balance():
    b = ["filterDept", "filterEmployee", "searchText"]
    cards = [
        {"key": "net", "title": "净余额", "unit": "元", "precision": 2, "definition": "借方为正、贷方为负的合计",
         "sql": f"SELECT COALESCE(SUM(balance), 0) AS value FROM {PB}\n{PB_WHERE}"},
        {"key": "debit", "title": "借方余额", "unit": "元", "precision": 2, "definition": "正余额合计",
         "sql": f"SELECT COALESCE(SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END), 0) AS value FROM {PB}\n{PB_WHERE}"},
        {"key": "credit", "title": "贷方余额", "unit": "元", "precision": 2, "definition": "负余额绝对值合计",
         "sql": f"SELECT COALESCE(SUM(CASE WHEN balance < 0 THEN ABS(balance) ELSE 0 END), 0) AS value FROM {PB}\n{PB_WHERE}"},
        {"key": "employee", "title": "涉及职工", "unit": "人", "precision": 0, "definition": "去重职工数",
         "sql": f"SELECT COUNT(DISTINCT employee_name) AS value FROM {PB}\n{PB_WHERE}"},
        {"key": "dept", "title": "涉及部门", "unit": "个", "precision": 0, "definition": "去重部门数",
         "sql": f"SELECT COUNT(DISTINCT employee_dept) AS value FROM {PB}\n{PB_WHERE}"},
    ]
    employee = (f"SELECT employee_name, SUM(balance) AS net_balance FROM {PB}\n{PB_WHERE}\n"
                "GROUP BY employee_name ORDER BY net_balance ASC, employee_name LIMIT 8")
    base = f"WITH base AS (\n  SELECT * FROM {PB}\n{PB_WHERE}\n)"
    subject = f"""{base}
SELECT '借方余额' AS name, COALESCE(SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END), 0) AS value FROM base
UNION ALL
SELECT '贷方余额' AS name, COALESCE(SUM(CASE WHEN balance < 0 THEN ABS(balance) ELSE 0 END), 0) AS value FROM base"""
    grouped = f"""WITH employee_balance AS (
  SELECT employee_name,
         employee_dept,
         SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END) AS debit_total,
         SUM(CASE WHEN balance < 0 THEN ABS(balance) ELSE 0 END) AS credit_total,
         SUM(balance) AS net_balance
  FROM {PB}
{PB_WHERE}
  GROUP BY employee_name, employee_dept
)"""
    ranking = f"""{grouped}
SELECT employee_name,
       TO_CHAR(net_balance, 'FM999,999,999,990.00') AS credit_net_amount,
       employee_dept
FROM employee_balance
WHERE net_balance < 0
ORDER BY net_balance ASC, employee_name
LIMIT 6"""
    summary = f"""{grouped}
SELECT employee_name,
       employee_dept,
       TO_CHAR(debit_total, 'FM999,999,999,990.00') AS debit_total,
       TO_CHAR(credit_total, 'FM999,999,999,990.00') AS credit_total,
       TO_CHAR(net_balance, 'FM999,999,999,990.00') AS net_balance,
       CASE WHEN net_balance <= -10000 THEN '贷方净额较大'
            WHEN net_balance < 0 THEN '贷方略高'
            WHEN net_balance >= 10000 THEN '借方净额较大'
            ELSE '基本平衡' END AS finance_focus
FROM employee_balance
ORDER BY ABS(net_balance) DESC, employee_name"""
    status = f"""{base},
summary AS (
  SELECT COALESCE(SUM(balance), 0) AS net_balance FROM base
),
dept_focus AS (
  SELECT employee_dept, SUM(balance) AS net_balance
  FROM base GROUP BY employee_dept ORDER BY ABS(SUM(balance)) DESC, employee_dept LIMIT 1
),
employee_focus AS (
  SELECT employee_name, employee_dept, SUM(balance) AS net_balance
  FROM base GROUP BY employee_name, employee_dept ORDER BY ABS(SUM(balance)) DESC, employee_name LIMIT 1
),
debit_focus AS (
  SELECT employee_dept, SUM(CASE WHEN balance > 0 THEN balance ELSE 0 END) AS debit_total
  FROM base GROUP BY employee_dept ORDER BY debit_total DESC, employee_dept LIMIT 1
)
SELECT '净额方向' AS title,
       CASE WHEN COALESCE((SELECT net_balance FROM summary), 0) < 0 THEN '贷方净额' ELSE '借方净额' END AS value,
       COALESCE((SELECT TO_CHAR(net_balance, 'FM999,999,999,990.00') || ' 元' FROM summary), '暂无数据') AS hint
UNION ALL
SELECT '重点部门',
       COALESCE((SELECT employee_dept FROM dept_focus), '暂无数据'),
       COALESCE((SELECT TO_CHAR(net_balance, 'FM999,999,999,990.00') || ' 元' FROM dept_focus), '暂无数据')
UNION ALL
SELECT '最大单人',
       COALESCE((SELECT employee_name FROM employee_focus), '暂无数据'),
       COALESCE((SELECT employee_dept || ' / ' || TO_CHAR(net_balance, 'FM999,999,999,990.00') || ' 元' FROM employee_focus), '暂无数据')
UNION ALL
SELECT '借方集中',
       COALESCE((SELECT employee_dept FROM debit_focus), '暂无数据'),
       COALESCE((SELECT TO_CHAR(debit_total, 'FM999,999,999,990.00') || ' 元借方' FROM debit_focus), '暂无数据')"""
    depts = f"SELECT DISTINCT employee_dept AS label, employee_dept AS value FROM {PB} WHERE employee_dept IS NOT NULL ORDER BY 1"
    people = (f"SELECT DISTINCT employee_name AS label, employee_name AS value FROM {PB} WHERE employee_name IS NOT NULL "
              "[[ AND employee_dept = {{filterDept}} ]] ORDER BY 1")
    p = "pb"
    c = header(p, "辅助余额（个人维度）", "金额单位：元 ｜ 正数为借方、负数为贷方 ｜ 可按部门、职工筛选或搜索",
               [{"label": "部门", "var": "filterDept", "width": 200, "placeholder": "全部", "sql": depts},
                {"label": "职工", "var": "filterEmployee", "width": 180, "placeholder": "全部", "sql": people,
                 "bindings": ["filterDept"]},
                {"label": "搜索", "var": "searchText", "width": 200, "placeholder": "姓名 / 部门 / 科目"}])
    c += kpis(p, cards, b, PB)
    c += panel("pb-employee", "职工净余额（贷方在前，元）", *middle(36, 720))
    c.append(axis_chart("pb-chart-employee", "bar-chart", "职工净余额", *inside(*middle(36, 720)), employee, b, "employee_name",
                        [("净余额", "net_balance")], [S["normal"]], horizontal=False, stackMode="off",
                        xAxisLabelRotate=0, xAxisLabelMaxLength=6))
    c += panel("pb-subject", "借贷结构", *middle(772, 440))
    c.append(pie("pb-chart-subject", "借贷结构", *inside(*middle(772, 440)), subject, b, "name", "value",
                 [S["normal"], "#D99A1E"]))
    c += panel("pb-ranking", "贷方净额排名（元）", *middle(1228, 656))
    c.append(table("pb-ranking-table", "贷方净额排名", *inside(*middle(1228, 656)), ranking, b, [
        ("employee_name", "职工", "left"), ("credit_net_amount", "贷方净额", "right"), ("employee_dept", "部门", "left")]))
    c += panel("pb-summary", "职工往来明细（元）", 36, LOW_Y, 1224, LOW_H)
    c.append(table("pb-summary-table", "职工往来明细", *inside(36, LOW_Y, 1224, LOW_H), summary, b, [
        ("employee_name", "职工", "left"), ("employee_dept", "部门", "left"), ("debit_total", "借方余额", "right"),
        ("credit_total", "贷方余额", "right"), ("net_balance", "净余额", "right"), ("finance_focus", "财务关注", "center")]))
    c += side_panel("pb-status", "重点关注", 1276, LOW_Y, 608, LOW_H, 4,
                    lambda *box: status_table("pb-status-table", "重点关注", *box, status, b), [
                        "只保留借方、贷方、净额三类常用指标。",
                        "净余额为正表示借方净额，为负表示贷方净额，适合做风险筛查。"])
    return screen("s10-fin-personal-balance-light", "辅助余额（个人维度·浅灰商务）", "辅助余额（个人维度）：净额、借方、贷方、人员与部门。第一版，浅灰商务配色。",
                  [{"key": "filterDept", "label": "部门", "type": "string", "defaultValue": ""},
                   {"key": "filterEmployee", "label": "职工", "type": "string", "defaultValue": "", "dependsOn": "filterDept"},
                   {"key": "searchText", "label": "搜索关键词", "type": "string", "defaultValue": ""}], c)


def overlaps(screen_spec: dict) -> list[str]:
    """Content components must stay inside the canvas; panels must not overlap each other."""
    problems = []
    boxes = []
    for c in screen_spec["components"]:
        if c["x"] < 0 or c["y"] < 0 or c["x"] + c["width"] > W or c["y"] + c["height"] > H:
            problems.append(f"{c['id']} leaves the canvas")
        if c["type"] == "shape" and c["id"].endswith("-panel"):
            boxes.append((c["id"], c["x"], c["y"], c["x"] + c["width"], c["y"] + c["height"]))
    for i, a in enumerate(boxes):
        for b in boxes[i + 1:]:
            if a[1] < b[3] and b[1] < a[3] and a[2] < b[4] and b[2] < a[4]:
                problems.append(f"{a[0]} overlaps {b[0]}")
    return problems


def main() -> int:
    out = HERE / "screens"
    out.mkdir(exist_ok=True)
    sums, failed = [], False
    for spec in (own_fund(), project_fund(), auxiliary_balance(), personal_balance()):
        for problem in overlaps(spec):
            failed = True
            print(f"BUG {spec['id']}: {problem}")
        data = (json.dumps(spec, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        path = out / f"{spec['id']}.json"
        path.write_bytes(data)
        sums.append(f"{hashlib.sha256(data).hexdigest()}  {path.name}")
        queries = sum(1 for c in spec["components"] if c.get("dataSource"))
        print(f"{path.name}: {len(spec['components'])} components, {queries} SQL")
    (out / "SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="utf-8")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
