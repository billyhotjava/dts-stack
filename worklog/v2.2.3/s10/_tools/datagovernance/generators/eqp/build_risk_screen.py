#!/usr/bin/env python3
"""Write the equipment risk screen (S10DC-191), first version for discussion with the customer.

Same look as the equipment tracking screen. Every query reads biz_ads_eqp_risk_board or biz_dws_eqp_risk_monthly from
the EQP package. The customer has no "release" concept, so status is about completion: 已完成 / 未完成, with 逾期未完成
(past 管控完成时间), 临期未完成 (due within 30 days), 未到期 and 未定管控时间. The four stacked series keep fixed colours.

Kept for history: since 2026-10-26 the delivered screen is maintained in 06patch and copied here by
../../sync_screens_from_06patch.py; do not overwrite 05-applications/eqp/current/gpmc-eqp-risk-20261026.json with this script.

Usage: python3 build_risk_screen.py <output.json>
"""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import json
import sys

DB = "{{DATABASE_ID}}"
PANEL = "rgba(12, 38, 82, 0.18)"
WHITE, NOTE = "#ffffff", "#c6e3ff"
RED, AMBER, BLUE, GREEN, GREY = "#ff5d5d", "#ffc645", "#58b4ff", "#2ee6a6", "#8fa7c4"
SOURCE = "设备风险台账（S10DC-191 测试数据）"
FREQUENCY = "随入湖批次刷新（当日基准）"
FILTERS = [("rootDeviceNo", "b.root_task_no"), ("leadDept", "b.lead_dept"), ("riskLevel", "b.risk_level"), ("doneGroup", "b.status_group")]
SCOPE = "受一级设备、牵头部门、风险级别、完成情况筛选控制"

components = []


def add(cid, ctype, name, x, y, w, h, z, config, query=None, bindings=()):
    component = {"id": cid, "type": ctype, "name": name, "x": x, "y": y, "width": w, "height": h, "zIndex": z,
                 "locked": False, "visible": True, "config": config}
    if query is not None:
        component["dataSource"] = {"type": "sql", "sqlConfig": {
            "databaseId": DB, "query": query, "queryTimeoutSeconds": 30, "maxRows": 2000,
            "parameterBindings": [{"name": key, "variableKey": key} for key in bindings]}}
    components.append(component)


def where(filters=FILTERS):
    return " ".join(f"[[AND {column} = {{{{{key}}}}}]]" for key, column in filters)


def keys(filters=FILTERS):
    return [key for key, _ in filters]


def shape(cid, name, x, y, w, h, radius=18):
    add(cid, "shape", name, x, y, w, h, 1, {"shapeType": "rect", "fillColor": PANEL, "borderColor": "transparent", "borderWidth": 0, "radius": radius})


def title(cid, name, x, y, w, h, text, size=20, weight="700", color=WHITE, align="flex-start"):
    add(cid, "title", name, x, y, w, h, 10 if size <= 20 else 20, {"text": text, "fontSize": size, "fontWeight": weight, "color": color, "textAlign": align})


def panel(cid, text, x, y, w, h):
    shape(f"risk-panel-{cid}", text, x, y, w, h)
    title(f"risk-panel-{cid}-title", text, x + 20, y + 20, w - 40, 28, text)


def note(definition, formula, unit="项", direction="NEUTRAL", scope=SCOPE):
    return {"displayName": None, "domain": "设备采购", "category": "风险", "unit": unit, "direction": direction,
            "definition": definition, "formula": formula, "scope": scope, "sourceTable": SOURCE, "frequency": FREQUENCY, "thresholds": None}


def card(cid, name, x, condition, metric, color=WHITE, suffix="项", precision=0, query=None):
    metric["displayName"] = name
    sql = query or f"SELECT count(*) AS v FROM public.biz_ads_eqp_risk_board b WHERE 1=1 {where()}{condition}"
    add(cid, "number-card", name, x, 140, 294, 110, 30, {
        "title": name, "value": 0, "suffix": suffix, "precision": precision, "titleFontSize": 17, "valueFontSize": 34,
        "titleColor": WHITE, "valueColor": color, "backgroundColor": "transparent", "valueField": "v", "metricNote": metric}, sql, keys())


def select(cid, name, key, x, w, query=None, options=None):
    config = {"label": name, "variableKey": key, "labelColor": WHITE, "labelFontSize": 16,
              "inputBackground": "rgba(88, 180, 255, 0.20)", "inputBorderColor": "rgba(39, 216, 255, 0.18)", "inputTextColor": WHITE,
              "optionSourceMode": "manual" if options else "data", "dataOptionLabelField": "label", "dataOptionValueField": "value",
              "dataOptionMax": 200, "optionBackground": "#0b2652", "optionTextColor": WHITE, "placeholder": "全部"}
    if options:
        config["options"] = [{"label": o, "value": o} for o in options]
        add(cid, "filter-select", name, x, 20, w, 64, 60, config)
    else:
        add(cid, "filter-select", name, x, 20, w, 64, 60, config, query, [])


STATUS_SERIES = [("逾期未完成", "b.status_code = 'OVERDUE'", RED), ("临期未完成", "b.status_code = 'DUE_SOON'", AMBER),
                 ("其他未完成", "b.status_code IN ('PENDING', 'NO_PLAN')", BLUE), ("已完成", "b.is_completed", GREEN)]


def stacked(cid, name, x, y, w, h, axis_label, axis_expr, order, horizontal=False, series=STATUS_SERIES, extra_where="", definition=""):
    sums = ", ".join(f'sum(CASE WHEN {cond} THEN 1 ELSE 0 END) AS "{label}"' for label, cond, _ in series)
    query = (f'SELECT {axis_expr} AS "{axis_label}", {sums} FROM public.biz_ads_eqp_risk_board b '
             f"WHERE {axis_expr} IS NOT NULL{extra_where} {where()} GROUP BY {axis_expr} ORDER BY {order}")
    add(cid, "bar-chart", name, x, y, w, h, 30, {
        "title": "", "horizontal": horizontal, "stackMode": "stack", "xAxisField": axis_label,
        "series": [{"field": label, "name": label} for label, _, _ in series], "seriesColors": [color for _, _, color in series],
        "legend": {"show": True}, "legendFontSize": 12, "axisFontSize": 13, "compactLayoutPreset": "off", "seriesLabelPosition": "none",
        "xAxisLabelRotate": 0, "xAxisLabelMaxLength": 0, "chartPaddingTop": 32, "chartPaddingBottom": 24, "chartPaddingLeft": 12,
        "chartPaddingRight": 16, "titleFontSize": 0, "axisLabelColor": WHITE,
        "metricNote": {"displayName": name, "definition": definition, "scope": SCOPE, "sourceTable": SOURCE, "frequency": FREQUENCY}}, query, keys())


# ── header ──
shape("risk-header-bg", "头部背景", 0, 0, 1920, 100, radius=0)
title("risk-header-title", "大屏标题", 44, 24, 850, 42, "设备采购风险管控驾驶舱", size=32, weight="800")
title("risk-header-note", "口径说明", 44, 80, 860, 28, "项目编号即设备编号 ｜ 完成状态以当日为基准 ｜ 30 天内到期算临期", size=17, weight="400", color=NOTE)
add("risk-header-time", "datetime", "时间", 1644, 28, 240, 36, 20, {"format": "YYYY-MM-DD HH:mm", "color": WHITE, "fontSize": 17})
select("risk-filter-root", "一级设备", "rootDeviceNo", 940, 220,
       "SELECT DISTINCT root_task_name AS label, root_task_no AS value FROM public.biz_ads_eqp_risk_board WHERE root_task_no IS NOT NULL ORDER BY root_task_no")
select("risk-filter-dept", "牵头部门", "leadDept", 1172, 200,
       "SELECT DISTINCT lead_dept AS label, lead_dept AS value FROM public.biz_ads_eqp_risk_board WHERE lead_dept IS NOT NULL ORDER BY lead_dept")
select("risk-filter-level", "风险级别", "riskLevel", 1384, 130, options=["高", "中", "低"])
select("risk-filter-done", "完成情况", "doneGroup", 1526, 110, options=["未完成", "已完成"])
title("risk-legend", "状态说明", 940, 92, 944, 26,
      "逾期未完成：过了管控完成时间仍未完成　临期未完成：30 天内到期　已完成：已填实际完成时间", size=16, weight="400", color=NOTE, align="flex-end")

# ── KPI ──
shape("risk-kpi-panel", "核心指标背景", 36, 132, 1848, 126)
card("risk-kpi-total", "风险总数", 44, "", note("风险台账中的风险条数", "Σ 风险"))
card("risk-kpi-open", "未完成", 352, " AND NOT b.is_completed", note("还没有实际完成时间的风险", "Σ 未完成风险", direction="DOWN"), color=AMBER)
card("risk-kpi-high", "高风险未完成", 660, " AND NOT b.is_completed AND b.risk_level = '高'", note("风险级别为高且未完成的风险", "Σ 高风险未完成", direction="DOWN"), color=RED)
card("risk-kpi-overdue", "逾期未完成", 968, " AND b.status_code = 'OVERDUE'", note("管控完成时间已过、仍未完成的风险", "Σ（基准日 > 管控完成时间 且 无实际完成时间）", direction="DOWN"), color=RED)
card("risk-kpi-due", "30 天内到期", 1276, " AND b.status_code = 'DUE_SOON'", note("未完成且管控完成时间在 30 天内的风险", "Σ（基准日 ≤ 管控完成时间 ≤ 基准日 + 30 天 且 无实际完成时间）", direction="DOWN"), color=AMBER)
card("risk-kpi-ontime", "按期完成率", 1584, "", note("按期完成的风险占有管控完成时间的已完成风险的比例", "按期完成 ÷（按期完成 + 逾期完成）× 100%", unit="%", direction="UP"),
     suffix="%", precision=1,
     query=("SELECT round(100.0 * sum(CASE WHEN b.status_code = 'DONE_ON_TIME' THEN 1 ELSE 0 END) / NULLIF(sum(CASE WHEN b.status_code IN ('DONE_ON_TIME', 'DONE_LATE') THEN 1 ELSE 0 END), 0), 1) AS v "
            f"FROM public.biz_ads_eqp_risk_board b WHERE 1=1 {where()}"))

# ── distributions ──
panel("category", "风险分类分布", 36, 284, 600, 300)
stacked("risk-category-bar", "风险分类分布", 52, 336, 568, 236, "分类", "b.risk_category",
        "CASE b.risk_category WHEN '技术' THEN 1 WHEN '进度' THEN 2 WHEN '成本' THEN 3 WHEN '设计' THEN 4 WHEN '质量' THEN 5 ELSE 6 END",
        definition="各风险分类的风险数，按完成状态分段")
panel("level", "风险级别与完成情况", 652, 284, 600, 300)
stacked("risk-level-bar", "风险级别与完成情况", 668, 336, 568, 236, "级别", "b.risk_level",
        "CASE b.risk_level WHEN '高' THEN 1 WHEN '中' THEN 2 ELSE 3 END", definition="高、中、低各级别的风险数，按完成状态分段")
panel("dept", "牵头部门未完成风险", 1268, 284, 616, 300)
stacked("risk-dept-bar", "牵头部门未完成风险", 1284, 336, 584, 236, "牵头部门", "b.lead_dept",
        "count(*), b.lead_dept DESC", horizontal=True, series=STATUS_SERIES[:3], extra_where=" AND NOT b.is_completed",
        definition="各牵头部门未完成的风险数，未完成多的排在前面")

# ── detail and trend ──
panel("detail", "风险明细（逾期未完成优先）", 36, 600, 1232, 456)
columns = [("风险名称", 250), ("设备", 170), ("分类", 64), ("级别", 56), ("管控完成", 110), ("实际完成", 110),
           ("完成情况", 116), ("逾期天数", 84), ("牵头部门", 140), ("责任人", 100)]
add("risk-detail-table", "table", "风险明细", 52, 640, 1200, 400, 30, {
    "title": "", "showHeader": True, "freezeHeader": True, "enableSort": False, "autoPageSize": True,
    "headerBackground": "#0f2a55", "headerColor": WHITE, "bodyColor": WHITE, "backgroundColor": "rgba(9,36,90,0.50)",
    "stripeColor": "rgba(72, 170, 255, 0.42)", "bodyBackground": "rgba(72, 170, 255, 0.42)",
    "oddRowBackground": "rgba(72, 170, 255, 0.42)", "evenRowBackground": "rgba(72, 170, 255, 0.42)",
    "rowHoverBackground": "rgba(96, 190, 255, 0.50)", "borderColor": "rgba(88, 180, 255, 0.20)", "minColumnWidth": 48, "titleFontSize": 0,
    "columns": [{"source": n, "alias": n, "width": w, **({"align": "center"} if n in ("分类", "级别", "逾期天数") else {})} for n, w in columns],
    "pageSize": 8, "fontSize": 15, "headerFontSize": 15,
    "conditionalRules": [
        {"columnKey": "逾期天数", "operator": ">=", "value": 1, "color": WHITE, "background": "#d9363e", "fontWeight": 700, "fontSize": 17},
        {"columnKey": "完成情况", "operator": "==", "value": "逾期未完成", "color": "#ff8a80", "fontWeight": 700},
        {"columnKey": "完成情况", "operator": "==", "value": "临期未完成", "color": "#ffd666", "fontWeight": 700},
        {"columnKey": "级别", "operator": "==", "value": "高", "color": "#ff8a80", "fontWeight": 700},
    ],
    "columnNotes": {
        "完成情况": {"displayName": "完成情况", "definition": "按期完成 / 逾期完成 / 已完成（无管控时间）/ 逾期未完成 / 临期未完成（30 天内到期）/ 未到期 / 未定管控时间，以当日为基准", "sourceTable": SOURCE, "frequency": FREQUENCY},
        "逾期天数": {"displayName": "逾期天数", "definition": "逾期未完成的风险：基准日 − 管控完成时间；其他状态不显示", "unit": "天", "sourceTable": SOURCE, "frequency": FREQUENCY},
    }},
    "SELECT b.risk_name AS \"风险名称\", b.device_name AS \"设备\", b.risk_category AS \"分类\", b.risk_level AS \"级别\", "
    "to_char(b.control_finish_date, 'YYYY-MM-DD') AS \"管控完成\", to_char(b.actual_finish_date, 'YYYY-MM-DD') AS \"实际完成\", "
    "b.status_label AS \"完成情况\", CASE WHEN b.is_overdue_open THEN b.overdue_days END AS \"逾期天数\", "
    f"b.lead_dept AS \"牵头部门\", b.resp_person AS \"责任人\" FROM public.biz_ads_eqp_risk_board b WHERE 1=1 {where()} ORDER BY b.attention_order",
    keys())
panel("trend", "按月管控到期与实际完成", 1284, 600, 600, 456)
monthly = [("rootDeviceNo", "m.root_task_no"), ("leadDept", "m.lead_dept"), ("riskLevel", "m.risk_level")]
add("risk-trend-bar", "bar-chart", "按月管控到期与实际完成", 1300, 652, 568, 388, 30, {
    "title": "", "horizontal": False, "stackMode": "off", "xAxisField": "月份",
    "series": [{"field": n, "name": n} for n in ("管控到期", "实际完成", "逾期未完成")], "seriesColors": [GREY, GREEN, RED],
    "legend": {"show": True}, "titleFontSize": 0, "legendFontSize": 12, "axisFontSize": 12, "compactLayoutPreset": "off",
    "seriesLabelPosition": "none", "xAxisLabelRotate": 30, "xAxisLabelMaxLength": 7, "chartPaddingTop": 32, "chartPaddingBottom": 36,
    "chartPaddingLeft": 8, "chartPaddingRight": 12, "axisLabelColor": WHITE,
    "metricNote": {"displayName": "按月管控到期与实际完成", "definition": "管控到期按管控完成时间所在月计数，实际完成按实际完成时间所在月计数，逾期未完成记在管控完成时间所在月",
                   "scope": "受一级设备、牵头部门、风险级别筛选控制，不受完成情况筛选影响", "sourceTable": SOURCE, "frequency": FREQUENCY}},
    "SELECT m.stat_month AS \"月份\", sum(m.due_cnt) AS \"管控到期\", sum(m.done_cnt) AS \"实际完成\", sum(m.overdue_open_cnt) AS \"逾期未完成\" "
    f"FROM public.biz_dws_eqp_risk_monthly m WHERE 1=1 {where(monthly)} GROUP BY m.stat_month ORDER BY m.stat_month",
    keys(monthly))

screen = {
    "schemaVersion": 2, "id": "gpmc-eqp-risk", "name": "设备采购风险管控驾驶舱",
    "description": "设备风险台账：按一级设备、牵头部门、风险级别和完成情况查看风险数量、逾期未完成和临期风险、分类分布与按月到期完成情况。项目编号即设备编号，状态以当日为基准。",
    "classification": "INTERNAL", "width": 1920, "height": 1080, "backgroundColor": "#115AAD", "theme": "dark-command",
    "globalVariables": [{"key": key, "label": label, "type": "string", "defaultValue": ""} for key, label in
                        [("rootDeviceNo", "一级设备"), ("leadDept", "牵头部门"), ("riskLevel", "风险级别"), ("doneGroup", "完成情况")]],
    "components": components,
}
ids = [c["id"] for c in components]
assert len(ids) == len(set(ids))
with open(sys.argv[1], "w", encoding="utf-8") as stream:
    stream.write(json.dumps(screen, ensure_ascii=False, indent=2) + "\n")
print(sys.argv[1], len(components), "components,", sum("dataSource" in c for c in components), "SQL")
