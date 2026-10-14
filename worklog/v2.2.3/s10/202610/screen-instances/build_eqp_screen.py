#!/usr/bin/env python3
"""生成《设备采购项目跟踪驾驶舱》大屏实例 JSON（服务端大屏规格 schemaVersion 2；v3/v4 历史模板标的 3 会被当前 analytics 拒绝）。

设计取向（对照 v4/bi/dashboard-series-design.md「浅色治理驾驶舱」）：
- enterprise-light 主题：浅灰蓝画布、白色面板、统一圆角与细边框，不用霓虹装饰；
- 第一行 6 个关键指标，主区域用分层甘特还原客户原始表"设备层级 × 月份节点"，
  右侧节点执行与资金执行，底部全层级跟踪明细（按原表顺序，健康状态红黄绿）；
- 一级设备 / 责任单位 / 健康状态三个全局筛选，所有组件联动。
数据全部取自 eqp 模型的物理表（biadmin.public），{{DATABASE_ID}} 由部署脚本替换。
"""
import json
from pathlib import Path

OUT = Path(__file__).resolve().parent / "gpmc-eqp-tracking-1014.json"
W, H = 1920, 1080
T = {  # 与设计器 ENTERPRISE.light 令牌一致
    "canvas": "#f0f4f8", "header": "#044B8C", "headerText": "#ffffff", "panel": "#ffffff",
    "panelBorder": "rgba(148, 163, 184, 0.28)", "text": "#0f172a", "textSecondary": "#334155",
    "textMuted": "#64748b", "accent": "#2563eb", "success": "#059669", "warning": "#d97706",
    "danger": "#dc2626", "info": "#0891b2", "tableHeader": "#e2e8f0", "tableEvenRow": "#f8fafc",
}
FILTERS = "[[AND {a}root_device_no = {{{{rootDeviceNo}}}}]] [[AND {a}resp_unit = {{{{respUnit}}}}]]"
BINDINGS = [{"name": "rootDeviceNo", "variableKey": "rootDeviceNo"}, {"name": "respUnit", "variableKey": "respUnit"}]
HEALTH_FILTER = "[[AND {a}health_label = {{{{healthLabel}}}}]]"
SOURCE = "设备采购项目跟踪表（项目1014）"
FREQ = "随入湖批次刷新（当日基准）"
SCOPE = "受一级设备/责任单位筛选控制；设备数与金额只统计叶子设备"

components = []


def add(cid, ctype, name, x, y, w, h, z, config, data_source=None):
    comp = {"id": cid, "type": ctype, "name": name, "x": x, "y": y, "width": w, "height": h,
            "zIndex": z, "locked": False, "visible": True, "config": config}
    if data_source is not None:
        comp["dataSource"] = data_source
    components.append(comp)


def sql(query, bindings=BINDINGS, max_rows=2000):
    return {"type": "sql", "sqlConfig": {"databaseId": "{{DATABASE_ID}}", "query": " ".join(query.split()),
                                         "queryTimeoutSeconds": 30, "maxRows": max_rows,
                                         "parameterBindings": bindings}}


def panel(cid, title, x, y, w, h, icon=""):
    add(cid, "section-panel", title, x, y, w, h, 10, {
        "title": title, "titleIcon": icon, "titleAlign": "left", "showHeader": True, "headerHeight": 40,
        "headerBackground": "transparent", "titleColor": T["text"], "borderStyle": "solid",
        "borderColor": [T["panelBorder"]], "borderWidth": 1, "borderRadius": 12,
        "backgroundColor": T["panel"], "backdropBlur": 0, "shadow": "subtle", "padding": 16})


def metric(code, name, unit, definition, formula, direction="NEUTRAL", category="基础", thresholds=None):
    return {"code": code, "displayName": name, "domain": "设备采购", "category": category, "unit": unit,
            "direction": direction, "definition": definition, "formula": formula, "scope": SCOPE,
            "sourceTable": SOURCE, "frequency": FREQ, "thresholds": thresholds, "excelRef": "项目1014.xlsx（客户原始表）"}


# ── 头部 ──
add("eqp-header-bg", "shape", "头部背景", 0, 0, W, 64, 90,
    {"shapeType": "rect", "fillColor": T["header"], "borderColor": "transparent", "borderWidth": 0, "radius": 0})
add("eqp-header-title", "title", "大屏标题", 24, 0, 760, 64, 95,
    {"text": "设备采购项目跟踪驾驶舱", "fontSize": 26, "fontWeight": "700", "color": T["headerText"], "textAlign": "flex-start"})
add("eqp-header-note", "title", "口径说明", 820, 0, 820, 64, 95,
    {"text": "金额单位：万元 ｜ 节点状态以当日为基准 ｜ 数据来源：项目1014 设备采购跟踪表", "fontSize": 14,
     "fontWeight": "400", "color": "rgba(255,255,255,0.78)", "textAlign": "flex-end"})
add("eqp-header-time", "datetime", "时间", W - 250, 0, 226, 64, 95,
    {"format": "YYYY-MM-DD HH:mm", "color": T["headerText"], "fontSize": 15})

# ── 筛选 ──
FILTER_STYLE = {"labelColor": T["textSecondary"], "inputBackground": "#ffffff", "inputBorderColor": "#cbd5e1",
                "inputTextColor": T["text"], "optionSourceMode": "data", "dataOptionLabelField": "label",
                "dataOptionValueField": "value", "dataOptionMax": 200, "optionBackground": "#ffffff",
                "optionTextColor": T["text"], "placeholder": "全部"}
add("eqp-filter-root", "filter-select", "一级设备", 24, 76, 300, 44, 60,
    {"label": "一级设备", "variableKey": "rootDeviceNo", **FILTER_STYLE},
    sql("SELECT DISTINCT root_device_name AS label, root_device_no AS value FROM public.biz_ads_eqp_tracking_board "
        "WHERE root_device_no IS NOT NULL ORDER BY root_device_no", bindings=[], max_rows=200))
add("eqp-filter-unit", "filter-select", "责任单位", 340, 76, 260, 44, 60,
    {"label": "责任单位", "variableKey": "respUnit", **FILTER_STYLE},
    sql("SELECT DISTINCT resp_unit AS label, resp_unit AS value FROM public.biz_ads_eqp_tracking_board "
        "WHERE resp_unit IS NOT NULL [[AND root_device_no = {{rootDeviceNo}}]] ORDER BY resp_unit",
        bindings=[BINDINGS[0]], max_rows=200))
add("eqp-filter-health", "filter-select", "健康状态", 616, 76, 220, 44, 60,
    {"label": "健康状态", "variableKey": "healthLabel", **FILTER_STYLE, "optionSourceMode": "manual",
     "options": [{"label": "滞后", "value": "滞后"}, {"label": "关注", "value": "关注"}, {"label": "正常", "value": "正常"}]})
add("eqp-legend", "title", "状态图例", 1180, 76, 716, 44, 60,
    {"text": "● 滞后：有逾期未完成节点或已过后墙未验收　● 关注：30 天内到期或逾期完成　● 正常",
     "fontSize": 13, "fontWeight": "400", "color": T["textMuted"], "textAlign": "flex-end"})

# ── 关键指标 ──
LEAF = "FROM public.biz_ads_eqp_tracking_board b WHERE b.is_leaf " + FILTERS.format(a="b.") + " " + HEALTH_FILTER.format(a="b.")
KPI_BINDINGS = BINDINGS + [{"name": "healthLabel", "variableKey": "healthLabel"}]
kpis = [
    ("eqp-kpi-devices", "采购设备数", "台", 0, T["accent"], "SELECT count(*) AS v " + LEAF,
     metric("pjm_eqp_device_cnt", "采购设备数", "台", "纳入跟踪的叶子设备数", "叶子设备计数")),
    ("eqp-kpi-sign-rate", "合同签署率", "%", 1, T["info"],
     "SELECT round(100.0 * sum(CASE WHEN b.contract_actual_date IS NOT NULL THEN 1 ELSE 0 END) / NULLIF(count(*), 0), 1) AS v " + LEAF,
     metric("pjm_eqp_contract_sign_rate", "合同签署率", "%", "已签合同设备占采购设备的比例", "已签合同设备数 ÷ 采购设备数 × 100%", "UP", "率")),
    ("eqp-kpi-progress", "节点完成率", "%", 1, T["success"],
     "SELECT round(100.0 * sum(b.completed_milestone_cnt) / NULLIF(sum(b.planned_milestone_cnt), 0), 1) AS v " + LEAF,
     metric("pjm_eqp_milestone_progress_rate", "节点完成率", "%", "已完成节点占已排计划节点的比例", "已完成节点数 ÷ 已排计划节点数 × 100%", "UP", "率")),
    ("eqp-kpi-overdue", "逾期未完成节点", "个", 0, T["danger"], "SELECT COALESCE(sum(b.overdue_milestone_cnt), 0) AS v " + LEAF,
     metric("pjm_eqp_overdue_milestone_cnt", "逾期未完成节点数", "个", "计划完成时间已过、仍未完成的节点数",
            "计划完成时间 < 基准日 且 实际完成时间为空 的节点计数", "DOWN", "预警", {"warning": 1, "critical": 3, "rule": ">="})),
    ("eqp-kpi-contract", "合同金额", "万元", 1, T["textSecondary"], "SELECT COALESCE(sum(b.contract_amount), 0) AS v " + LEAF,
     metric("pjm_eqp_contract_amount", "合同金额", "万元", "已签合同的叶子设备合同金额合计", "Σ 合同金额（叶子设备）")),
    ("eqp-kpi-pay-rate", "付款进度", "%", 1, T["warning"],
     "SELECT round(100.0 * sum(b.paid_amount) / NULLIF(sum(b.contract_amount), 0), 1) AS v " + LEAF,
     metric("pjm_eqp_payment_rate", "付款进度", "%", "已付款占合同金额的比例", "已付款金额 ÷ 合同金额 × 100%", "UP", "率")),
]
card_w, gap, x0, y0, card_h = 298, 16, 24, 132, 104
for i, (cid, title, unit, precision, color, query, note) in enumerate(kpis):
    x = x0 + i * (card_w + gap)
    add(f"{cid}-bg", "shape", f"{title}-卡片", x, y0, card_w, card_h, 20,
        {"shapeType": "rect", "fillColor": T["panel"], "borderColor": T["panelBorder"], "borderWidth": 1, "radius": 12})
    add(f"{cid}-bar", "shape", f"{title}-色条", x, y0 + 18, 4, card_h - 36, 25,
        {"shapeType": "rect", "fillColor": color, "borderColor": "transparent", "borderWidth": 0, "radius": 2})
    add(cid, "number-card", title, x + 16, y0 + 8, card_w - 28, card_h - 16, 30,
        {"title": title, "value": 0, "suffix": unit, "precision": precision, "titleFontSize": 15, "valueFontSize": 34,
         "titleColor": T["textMuted"], "valueColor": color if cid == "eqp-kpi-overdue" else T["text"],
         "backgroundColor": "transparent", "valueField": "v", "metricNote": note, "metricCode": note["code"]},
        sql(query, KPI_BINDINGS))

# ── 主区域：分层甘特 ──
MAIN_Y, MAIN_H = 252, 452
panel("eqp-panel-gantt", "设备采购分层甘特（点击一级设备查看节点明细）", 24, MAIN_Y, 1252, MAIN_H, "📅")
gantt_sql = f"""
SELECT m.root_device_name AS "重大项目",
       concat_ws(' · ', m.subsystem_name, m.device_name) AS "子项目",
       m.milestone_label AS "任务",
       m.stage_label AS "类型",
       to_char(COALESCE(m.segment_start_date, m.plan_date - 30), 'YYYY-MM-DD') AS "计划开始日期",
       to_char(m.plan_date, 'YYYY-MM-DD') AS "计划完成日期",
       to_char(m.actual_date, 'YYYY-MM-DD') AS "实际完成日期",
       m.is_completed AS "是否完成",
       m.is_overdue_completed AS "是否超期完成",
       m.is_overdue_open AS "是否未完成",
       m.delay_days AS "延期天数",
       CASE m.status_code WHEN 'OVERDUE' THEN '高' WHEN 'DUE_SOON' THEN '中' ELSE '低' END AS "风险等级",
       m.status_label AS "完成情况",
       m.resp_unit AS "责任科室",
       m.resp_person AS "责任人"
FROM public.biz_dwd_eqp_milestone m
JOIN public.biz_ads_eqp_tracking_board b ON b.device_no = m.device_no
WHERE m.plan_date IS NOT NULL {FILTERS.format(a='m.')} {HEALTH_FILTER.format(a='b.')}
ORDER BY m.display_order, m.milestone_seq
"""
add("eqp-gantt", "gantt-chart", "设备采购分层甘特", 40, MAIN_Y + 48, 1220, MAIN_H - 64, 30,
    {"title": "", "renderMode": "board-hierarchical", "defaultZoom": "month", "sideTextColor": T["textSecondary"], "tasks": []},
    sql(gantt_sql, KPI_BINDINGS, max_rows=5000))

# ── 右侧：节点执行 ──
RX, RW = 1292, 604
panel("eqp-panel-milestone", "节点执行情况", RX, MAIN_Y, RW, 220, "🧭")
add("eqp-milestone-bar", "bar-chart", "节点执行情况", RX + 12, MAIN_Y + 44, RW - 24, 168, 30,
    {"title": "", "horizontal": False, "stackMode": "stack", "xAxisField": "节点",
     "series": [{"field": "按期完成", "name": "按期完成"}, {"field": "逾期完成", "name": "逾期完成"},
                {"field": "逾期未完成", "name": "逾期未完成"}, {"field": "待完成", "name": "待完成"}],
     "colors": [T["success"], "#f59e0b", T["danger"], "#93c5fd"], "legend": {"show": True},
     "titleFontSize": 0, "axisLabelColor": T["textSecondary"],
     "metricNote": {"displayName": "节点执行情况", "definition": "7 个标准节点各自的完成与逾期构成",
                    "scope": SCOPE, "sourceTable": SOURCE, "frequency": FREQ}},
    sql("""SELECT p.milestone_label AS "节点", sum(p.on_time_cnt) AS "按期完成", sum(p.done_late_cnt) AS "逾期完成",
           sum(p.overdue_open_cnt) AS "逾期未完成", sum(p.due_soon_cnt + p.pending_cnt) AS "待完成"
           FROM public.biz_dws_eqp_milestone_progress p WHERE 1=1 """ + FILTERS.format(a="p.") + """
           GROUP BY p.milestone_label, p.milestone_seq ORDER BY p.milestone_seq"""))

# ── 右侧：资金执行 ──
FY = MAIN_Y + 236
panel("eqp-panel-funding", "资金计划与执行（万元）", RX, FY, RW, MAIN_H - 236, "💰")
add("eqp-funding-bar", "bar-chart", "资金计划与执行", RX + 12, FY + 44, RW - 24, MAIN_H - 236 - 52, 30,
    {"title": "", "horizontal": False, "stackMode": "off", "xAxisField": "月份",
     "series": [{"field": "计划付款", "name": "计划付款"}, {"field": "实际付款", "name": "实际付款"}],
     "colors": ["#cbd5e1", T["accent"]], "legend": {"show": True}, "titleFontSize": 0,
     "axisLabelColor": T["textSecondary"],
     "metricNote": {"displayName": "资金计划与执行", "definition": "按月对比计划付款（合同金额 × 付款比例）与实际付款",
                    "scope": SCOPE, "sourceTable": SOURCE, "frequency": FREQ}},
    sql("""SELECT f.period_month AS "月份", sum(f.plan_amount) AS "计划付款", sum(f.actual_amount) AS "实际付款"
           FROM public.biz_dws_eqp_payment_monthly f WHERE 1=1 """ + FILTERS.format(a="f.") + """
           GROUP BY f.period_month ORDER BY f.period_month"""))

# ── 底部：跟踪明细 ──
TY = MAIN_Y + MAIN_H + 16
panel("eqp-panel-detail", "设备采购跟踪明细（按客户原表层级与顺序）", 24, TY, W - 48, H - TY - 16, "📋")
detail_sql = f"""
SELECT b.seq_no AS "序号",
       concat(CASE b.level_no WHEN 2 THEN '　' WHEN 3 THEN '　　' WHEN 4 THEN '　　　' ELSE '' END, b.device_name) AS "设备名称",
       b.resp_unit AS "责任单位", b.resp_person AS "责任人",
       to_char(b.capability_deadline, 'YYYY-MM-DD') AS "后墙时间",
       b.approved_amount AS "批复金额", b.contract_amount AS "合同金额", b.paid_amount AS "已付款",
       b.unpaid_amount AS "未付款", b.payment_rate AS "付款进度",
       b.current_stage_label AS "当前阶段", b.next_milestone_label AS "下一节点",
       to_char(b.next_milestone_plan_date, 'YYYY-MM-DD') AS "下一节点计划",
       b.overdue_milestone_cnt AS "逾期节点", b.health_label AS "健康状态"
FROM public.biz_ads_eqp_tracking_board b
WHERE 1=1 {FILTERS.format(a='b.')} {HEALTH_FILTER.format(a='b.')}
ORDER BY b.display_order
"""
cols = [("序号", 64), ("设备名称", 230), ("责任单位", 130), ("责任人", 80), ("后墙时间", 110), ("批复金额", 100),
        ("合同金额", 100), ("已付款", 100), ("未付款", 100), ("付款进度", 96), ("当前阶段", 140), ("下一节点", 140),
        ("下一节点计划", 120), ("逾期节点", 84), ("健康状态", 90)]
add("eqp-detail-table", "table", "设备采购跟踪明细", 40, TY + 48, W - 80, H - TY - 16 - 60, 30,
    {"title": "", "columns": [{"source": c, "alias": c, "width": w} for c, w in cols],
     "pageSize": 8, "autoPageSize": True, "showHeader": True, "freezeHeader": True, "enableSort": False,
     "headerBackground": T["tableHeader"], "headerColor": T["text"], "bodyColor": T["textSecondary"],
     "backgroundColor": T["panel"], "stripeColor": T["tableEvenRow"], "borderColor": "rgba(148,163,184,0.25)",
     "fontSize": 13, "headerFontSize": 13, "titleFontSize": 0,
     "conditionalRules": [
         {"columnKey": "健康状态", "operator": "==", "value": "滞后", "color": "#991b1b", "background": "rgba(254, 226, 226, 0.92)"},
         {"columnKey": "健康状态", "operator": "==", "value": "关注", "color": "#92400e", "background": "rgba(254, 243, 199, 0.92)"},
         {"columnKey": "健康状态", "operator": "==", "value": "正常", "color": "#065f46", "background": "rgba(209, 250, 229, 0.92)"},
         {"columnKey": "逾期节点", "operator": ">=", "value": 1, "color": "#991b1b"},
     ],
     "columnNotes": {
         "付款进度": metric("pjm_eqp_payment_rate", "付款进度", "%", "已付款占合同金额的比例", "已付款金额 ÷ 合同金额 × 100%", "UP", "率"),
         "健康状态": {"displayName": "健康状态", "definition": "滞后=有逾期未完成节点或已过后墙未验收；关注=30 天内到期或逾期完成；正常=按计划推进",
                    "sourceTable": SOURCE, "frequency": FREQ},
         "未付款": {"displayName": "未付款金额", "definition": "表内未填时按 合同金额 − 已付款金额 补算", "unit": "万元",
                  "sourceTable": SOURCE, "frequency": FREQ},
     }},
    sql(detail_sql, KPI_BINDINGS, max_rows=2000))

screen = {
    "schemaVersion": 2,
    "id": "gpmc-eqp-tracking-1014",
    "name": "设备采购项目跟踪驾驶舱",
    "description": "设备采购项目跟踪（客户《项目1014》）：设备层级 × 7 个采购节点的分层甘特、节点执行、资金计划与执行、全层级跟踪明细。金额单位万元，状态以当日为基准。",
    "classification": "INTERNAL",
    "width": W,
    "height": H,
    "backgroundColor": T["canvas"],
    "theme": "enterprise-light",
    "globalVariables": [
        {"key": "rootDeviceNo", "label": "一级设备", "type": "string", "defaultValue": ""},
        {"key": "respUnit", "label": "责任单位", "type": "string", "defaultValue": "", "dependsOn": "rootDeviceNo"},
        {"key": "healthLabel", "label": "健康状态", "type": "string", "defaultValue": ""},
    ],
    "components": components,
}
OUT.write_text(json.dumps(screen, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"wrote {OUT.name}: {len(components)} components")
