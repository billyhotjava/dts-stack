#!/usr/bin/env python3
"""生成《设备采购项目跟踪驾驶舱》大屏实例 JSON（服务端大屏规格 schemaVersion 2；v3/v4 历史模板标的 3 会被当前 analytics 拒绝）。

设计取向（对照 v4/pjm/screen-instances 的执行、预算看板）：
- dark-command 主题：蓝色画布、半透明深蓝面板、白色文字与统一圆角；
- 第一行 6 个关键指标；主区域左侧放大的甘特（每台设备一行，点开看 7 个节点），
  右侧逾期任务详情和缩小的资金计划与执行（S10DC-177：付款计划暂无数据接入）；
  底部全层级跟踪明细（按原表顺序，健康状态红黄绿）和节点执行情况；
- 一级设备 / 责任单位 / 健康状态三个全局筛选，所有组件联动。
数据全部取自 eqp 模型的物理表（biadmin.public），{{DATABASE_ID}} 由部署脚本替换。
"""
import json
from copy import deepcopy
from pathlib import Path

OUT = Path(__file__).resolve().parent / "gpmc-eqp-tracking-1014.json"
W, H = 1920, 1080
T = {  # 与 v4/pjm/screen-instances 的蓝色看板保持一致
    "canvas": "#115AAD", "header": "rgba(12, 38, 82, 0.18)", "headerText": "#ffffff",
    "panel": "rgba(12, 38, 82, 0.18)", "panelBorder": "transparent",
    "text": "#ffffff", "textSecondary": "#ffffff", "textMuted": "#c6e3ff",
    "accent": "#27d8ff", "success": "#2ee6a6", "warning": "#ffc645",
    "danger": "#ff5d5d", "info": "#58b4ff", "tableHeader": "#0f2a55",
    "tableEvenRow": "rgba(72, 170, 255, 0.42)",
}
FILTERS = "[[AND {a}root_task_no = {{{{rootDeviceNo}}}}]] [[AND {a}resp_unit = {{{{respUnit}}}}]]"
BINDINGS = [{"name": "rootDeviceNo", "variableKey": "rootDeviceNo"}, {"name": "respUnit", "variableKey": "respUnit"}]
HEALTH_FILTER = "[[AND {a}health_label = {{{{healthLabel}}}}]]"
SOURCE = "设备采购项目跟踪表（项目1014）"
FREQ = "随入湖批次刷新（当日基准）"
SCOPE = "受一级设备/责任单位筛选控制；设备即任务，设备数只计叶子；金额从最小节点逐级累加（筛选后按各任务贡献值求和）"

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


def panel(cid, title, x, y, w, h):
    add(cid, "shape", title, x, y, w, h, 1, {
        "shapeType": "rect", "fillColor": T["panel"], "borderColor": "transparent",
        "borderWidth": 0, "radius": 18})
    add(f"{cid}-title", "title", title, x + 20, y + 20, w - 40, 28, 10, {
        "text": title, "fontSize": 20, "fontWeight": "700",
        "color": T["text"], "textAlign": "flex-start"})


def metric(code, name, unit, definition, formula, direction="NEUTRAL", category="基础", thresholds=None):
    return {"code": code, "displayName": name, "domain": "设备采购", "category": category, "unit": unit,
            "direction": direction, "definition": definition, "formula": formula, "scope": SCOPE,
            "sourceTable": SOURCE, "frequency": FREQ, "thresholds": thresholds, "excelRef": "项目1014.xlsx（客户原始表）"}


# ── 头部：沿用 PJM 的标题、右侧筛选和半透明顶栏 ──
add("eqp-header-bg", "shape", "头部背景", 0, 0, W, 100, 1,
    {"shapeType": "rect", "fillColor": T["header"], "borderColor": "transparent", "borderWidth": 0, "radius": 0})
add("eqp-header-title", "title", "大屏标题", 44, 24, 850, 42, 20,
    {"text": "设备采购项目跟踪驾驶舱", "fontSize": 32, "fontWeight": "800", "color": T["headerText"], "textAlign": "flex-start"})
add("eqp-header-note", "title", "口径说明", 44, 80, 860, 28, 20,
    {"text": "设备层级 × 7 个采购节点 ｜ 金额单位：万元 ｜ 状态以当日为基准", "fontSize": 17,
     "fontWeight": "400", "color": T["textMuted"], "textAlign": "flex-start"})
add("eqp-header-time", "datetime", "时间", 1644, 28, 240, 36, 20,
    {"format": "YYYY-MM-DD HH:mm", "color": T["headerText"], "fontSize": 17})

# ── 筛选：标签和输入框完整占用 64 像素高度 ──
FILTER_STYLE = {"labelColor": T["text"], "labelFontSize": 16,
                "inputBackground": "rgba(88, 180, 255, 0.20)", "inputBorderColor": "rgba(39, 216, 255, 0.18)",
                "inputTextColor": T["text"], "optionSourceMode": "data", "dataOptionLabelField": "label",
                "dataOptionValueField": "value", "dataOptionMax": 200, "optionBackground": "#0b2652",
                "optionTextColor": T["text"], "placeholder": "全部"}
add("eqp-filter-root", "filter-select", "一级设备", 940, 20, 260, 64, 60,
    {"label": "一级设备", "variableKey": "rootDeviceNo", **FILTER_STYLE},
    sql("SELECT DISTINCT root_task_name AS label, root_task_no AS value FROM public.biz_ads_eqp_tracking_board "
        "WHERE root_task_no IS NOT NULL ORDER BY root_task_no", bindings=[], max_rows=200))
add("eqp-filter-unit", "filter-select", "责任单位", 1216, 20, 230, 64, 60,
    {"label": "责任单位", "variableKey": "respUnit", **FILTER_STYLE},
    sql("SELECT DISTINCT resp_unit AS label, resp_unit AS value FROM public.biz_ads_eqp_tracking_board "
        "WHERE resp_unit IS NOT NULL [[AND root_task_no = {{rootDeviceNo}}]] ORDER BY resp_unit",
        bindings=[BINDINGS[0]], max_rows=200))
add("eqp-filter-health", "filter-select", "健康状态", 1462, 20, 166, 64, 60,
    {"label": "健康状态", "variableKey": "healthLabel", **FILTER_STYLE, "optionSourceMode": "manual",
     "options": [{"label": "滞后", "value": "滞后"}, {"label": "关注", "value": "关注"}, {"label": "正常", "value": "正常"}]})
add("eqp-legend", "title", "状态图例", 940, 92, 944, 26, 20,
    {"text": "滞后：逾期未完成或过后墙未验收　关注：30 天内到期或逾期完成　正常：按计划推进",
     "fontSize": 16, "fontWeight": "400", "color": T["textMuted"], "textAlign": "flex-end"})

# ── 关键指标 ──
LEAF = "FROM public.biz_ads_eqp_tracking_board b WHERE b.is_leaf " + FILTERS.format(a="b.") + " " + HEALTH_FILTER.format(a="b.")
# 金额按各任务贡献值求和：不筛选时等于一级任务逐级汇总之和，按责任单位筛选也不重复计数
ALL_TASKS = "FROM public.biz_ads_eqp_tracking_board b WHERE 1=1 " + FILTERS.format(a="b.") + " " + HEALTH_FILTER.format(a="b.")
# 节点按任务自己的节点统计（含上级任务自己的节点），只计需要的节点
NODES = ("FROM public.biz_dwd_eqp_milestone m JOIN public.biz_ads_eqp_tracking_board b ON b.task_no = m.task_no "
         "WHERE m.is_required " + FILTERS.format(a="m.") + " " + HEALTH_FILTER.format(a="b."))
KPI_BINDINGS = BINDINGS + [{"name": "healthLabel", "variableKey": "healthLabel"}]
kpis = [
    ("eqp-kpi-devices", "采购设备数", "台", 0, T["accent"], "SELECT count(*) AS v " + LEAF,
     metric("pjm_eqp_device_cnt", "采购设备数", "台", "纳入跟踪的叶子设备数（设备即任务）", "叶子任务计数")),
    ("eqp-kpi-sign-rate", "合同签署率", "%", 1, T["info"],
     "SELECT round(100.0 * sum(CASE WHEN b.contract_actual_date IS NOT NULL THEN 1 ELSE 0 END) / NULLIF(count(*), 0), 1) AS v " + LEAF,
     metric("pjm_eqp_contract_sign_rate", "合同签署率", "%", "已签合同设备占采购设备的比例", "已签合同设备数 ÷ 采购设备数 × 100%", "UP", "率")),
    ("eqp-kpi-progress", "节点完成率", "%", 1, T["success"],
     "SELECT round(100.0 * sum(CASE WHEN m.is_completed THEN 1 ELSE 0 END) / NULLIF(count(*), 0), 1) AS v " + NODES,
     metric("pjm_eqp_milestone_progress_rate", "节点完成率", "%", "已完成节点占需要节点的比例（没有计划完成时间的节点不需要）", "已完成节点数 ÷ 需要的节点数 × 100%", "UP", "率")),
    ("eqp-kpi-overdue", "逾期未完成节点", "个", 0, T["danger"], "SELECT count(*) AS v " + NODES + " AND m.status_code = 'OVERDUE'",
     metric("pjm_eqp_overdue_milestone_cnt", "逾期未完成节点数", "个", "计划完成时间已过、仍未完成的节点数",
            "计划完成时间 < 基准日 且 实际完成时间为空 的节点计数", "DOWN", "预警", {"warning": 1, "critical": 3, "rule": ">"})),
    ("eqp-kpi-contract", "合同金额", "万元", 1, T["textSecondary"], "SELECT COALESCE(sum(b.contract_contrib), 0) AS v " + ALL_TASKS,
     metric("pjm_eqp_contract_amount", "合同金额", "万元", "合同金额逐级汇总值", "Σ 合同金额，从最小节点开始累加到上级（下级有值取下级之和，下级都没值取本节点填报值）")),
    ("eqp-kpi-pay-rate", "付款进度", "%", 1, T["warning"],
     "SELECT round(100.0 * sum(b.paid_contrib) / NULLIF(sum(b.contract_contrib), 0), 1) AS v " + ALL_TASKS,
     metric("pjm_eqp_payment_rate", "付款进度", "%", "已付款占合同金额的比例", "已付款金额 ÷ 合同金额 × 100%", "UP", "率")),
]
add("eqp-kpi-panel", "shape", "核心指标背景", 36, 132, 1848, 126, 1,
    {"shapeType": "rect", "fillColor": T["panel"], "borderColor": "transparent", "borderWidth": 0, "radius": 18})
card_w, gap, x0, y0, card_h = 294, 14, 44, 140, 110
for i, (cid, title, unit, precision, color, query, note) in enumerate(kpis):
    x = x0 + i * (card_w + gap)
    add(cid, "number-card", title, x, y0, card_w, card_h, 30,
        {"title": title, "value": 0, "suffix": unit, "precision": precision, "titleFontSize": 17, "valueFontSize": 34,
         "titleColor": T["text"], "valueColor": color if cid == "eqp-kpi-overdue" else T["text"],
         "backgroundColor": "transparent", "valueField": "v", "metricNote": note, "metricCode": note["code"]},
        sql(query, KPI_BINDINGS))

# ── 主区域：设备甘特 ──
# 左侧甘特 1240 宽；右侧一列放逾期任务详情（上）和资金计划与执行（下）；底部明细与节点执行同样左右分开。
MAIN_Y, MAIN_H = 284, 480
GW = 1240
RX, RW = 36 + GW + 16, W - 36 - (36 + GW + 16)
panel("eqp-panel-gantt", "设备采购甘特（每台设备一行，点击查看节点明细）", 36, MAIN_Y, GW, MAIN_H)
# 甘特组件按“重大项目”列分行、按“子项目”列分组：一行一台设备（序号只在同级内编号，不能当行名；
# 同名设备补上级名称，避免被合并成一行），组内按采购 / 交付 / 验收归档三个阶段分组，行颜色直接反映这台设备的逾期情况。
gantt_sql = f"""
SELECT CASE WHEN min(m.task_no) OVER (PARTITION BY m.task_name) <> max(m.task_no) OVER (PARTITION BY m.task_name)
            THEN concat(m.task_name, '（', m.parent_task_name, '）') ELSE m.task_name END AS "重大项目",
       m.stage_label AS "子项目",
       m.milestone_label AS "任务",
       m.stage_label AS "类型",
       to_char(m.plan_start_date, 'YYYY-MM-DD') AS "计划开始日期",
       to_char(m.plan_finish_date, 'YYYY-MM-DD') AS "计划完成日期",
       to_char(m.actual_start_date, 'YYYY-MM-DD') AS "实际开始日期",
       to_char(m.actual_finish_date, 'YYYY-MM-DD') AS "实际完成日期",
       m.is_completed AS "是否完成",
       m.is_overdue_completed AS "是否超期完成",
       m.is_overdue_open AS "是否未完成",
       m.delay_days AS "延期天数",
       CASE m.status_code WHEN 'OVERDUE' THEN '高' WHEN 'DUE_SOON' THEN '中' ELSE '低' END AS "风险等级",
       m.status_label AS "完成情况",
       m.resp_unit AS "责任科室",
       m.resp_person AS "责任人"
FROM public.biz_dwd_eqp_milestone m
JOIN public.biz_ads_eqp_tracking_board b ON b.task_no = m.task_no
WHERE m.is_required {FILTERS.format(a='m.')} {HEALTH_FILTER.format(a='b.')}
ORDER BY m.display_order, m.milestone_seq
"""
add("eqp-gantt", "gantt-chart", "设备采购甘特", 52, MAIN_Y + 60, GW - 32, MAIN_H - 76, 30,
    {"title": "", "renderMode": "board-hierarchical", "defaultZoom": "month", "sideTextColor": T["text"],
     # 节点只有 计划开始 / 计划完成 / 实际完成：明细弹窗按这三列展示，图例去掉基线与里程碑，隐藏 PJM 专用的空信息项
     "detailColumns": "planRange", "detailLegend": ["plan", "actual", "today"], "detailHideEmptyInfo": True,
     "backgroundColor": "transparent", "titleColor": T["text"], "tasks": []},
    sql(gantt_sql, KPI_BINDINGS, max_rows=5000))

# ── 表格公共样式：逾期任务详情与跟踪明细共用 ──
TABLE_STYLE = {
    "title": "", "showHeader": True, "freezeHeader": True, "enableSort": False, "autoPageSize": True,
    "headerBackground": T["tableHeader"], "headerColor": T["text"], "bodyColor": T["text"],
    "backgroundColor": "rgba(9,36,90,0.50)", "stripeColor": T["tableEvenRow"],
    "bodyBackground": T["tableEvenRow"], "oddRowBackground": T["tableEvenRow"],
    "evenRowBackground": T["tableEvenRow"], "rowHoverBackground": "rgba(96, 190, 255, 0.50)",
    "borderColor": "rgba(88, 180, 255, 0.20)", "minColumnWidth": 48, "titleFontSize": 0,
}

# ── 右侧上：逾期任务详情 ──
# 两类事项正是"滞后"的来源：逾期未完成的节点；叶子设备过了后墙仍未验收（该设备已有逾期节点时不重复列出）。
OV_H = 300
panel("eqp-panel-overdue", "逾期任务详情", RX, MAIN_Y, RW, OV_H)
overdue_sql = f"""
SELECT o.task_name AS "设备", o.item AS "逾期事项",
       to_char(o.due_date, 'YYYY-MM-DD') AS "应完成", o.delay_days AS "逾期天数", o.resp_unit AS "责任单位"
FROM (
  SELECT m.display_order, m.milestone_seq AS item_seq, m.task_name, m.milestone_label AS item,
         m.plan_finish_date AS due_date, m.delay_days, m.resp_unit
  FROM public.biz_dwd_eqp_milestone m
  JOIN public.biz_ads_eqp_tracking_board b ON b.task_no = m.task_no
  WHERE m.status_code = 'OVERDUE' {FILTERS.format(a='m.')} {HEALTH_FILTER.format(a='b.')}
  UNION ALL
  SELECT b.display_order, 99 AS item_seq, b.task_name, '后墙到期未验收' AS item,
         b.capability_deadline AS due_date, -b.days_to_deadline AS delay_days, b.resp_unit
  FROM public.biz_ads_eqp_tracking_board b
  WHERE b.is_leaf AND b.days_to_deadline < 0 AND b.accept_actual_date IS NULL AND b.overdue_milestone_cnt = 0
        {FILTERS.format(a='b.')} {HEALTH_FILTER.format(a='b.')}
) o
ORDER BY o.delay_days DESC, o.display_order, o.item_seq
"""
overdue_cols = [("设备", 176), ("逾期事项", 120), ("应完成", 100), ("逾期天数", 76), ("责任单位", 88)]
add("eqp-overdue-table", "table", "逾期任务详情", RX + 16, MAIN_Y + 60, RW - 32, OV_H - 76, 30,
    {**TABLE_STYLE, "columns": [{"source": c, "alias": c, "width": w} for c, w in overdue_cols],
     "pageSize": 5, "fontSize": 15, "headerFontSize": 15,
     "conditionalRules": [{"columnKey": "逾期天数", "operator": ">=", "value": 1, "color": "#ffd2d2"}],
     "columnNotes": {
         "逾期事项": {"displayName": "逾期事项", "definition": "逾期未完成的节点（计划完成时间已过、仍未完成）；叶子设备过了后墙时间仍未验收时列为“后墙到期未验收”",
                    "sourceTable": SOURCE, "frequency": FREQ},
         "逾期天数": {"displayName": "逾期天数", "definition": "基准日 − 应完成日期（节点取计划完成时间，后墙事项取后墙时间）", "unit": "天",
                    "sourceTable": SOURCE, "frequency": FREQ},
     }},
    sql(overdue_sql, KPI_BINDINGS, max_rows=500))

# ── 右侧下：资金计划与执行（缩小；付款计划未接入时为空） ──
FY, FH = MAIN_Y + OV_H + 16, MAIN_H - OV_H - 16
panel("eqp-panel-funding", "资金计划与执行（万元）", RX, FY, RW, FH)
add("eqp-funding-note", "title", "资金数据说明", RX + 260, FY + 22, RW - 280, 24, 10,
    {"text": "来源：项目付款计划，未接入时为空", "fontSize": 13, "fontWeight": "400",
     "color": T["textMuted"], "textAlign": "flex-end"})
add("eqp-funding-bar", "bar-chart", "资金计划与执行", RX + 16, FY + 50, RW - 32, FH - 58, 30,
    {"title": "", "horizontal": False, "stackMode": "off", "xAxisField": "月份",
     "series": [{"field": "计划付款", "name": "计划付款"}, {"field": "实际付款", "name": "实际付款"}],
     "seriesColors": ["#8fa7c4", T["accent"]], "legend": {"show": True}, "titleFontSize": 0,
     "legendFontSize": 12, "axisFontSize": 12, "compactLayoutPreset": "off",
     "seriesLabelPosition": "none", "xAxisLabelRotate": 0, "xAxisLabelMaxLength": 7,
     "chartPaddingTop": 8, "chartPaddingBottom": 24, "chartPaddingLeft": 8, "chartPaddingRight": 12,
     "axisLabelColor": T["text"],
     "metricNote": {"displayName": "资金计划与执行", "definition": "按月对比计划付款（合同金额 × 付款比例）与实际付款",
                    "scope": SCOPE, "sourceTable": "项目付款计划（项目1014）", "frequency": FREQ}},
    sql("""SELECT f.period_month AS "月份", sum(f.plan_amount) AS "计划付款", sum(f.actual_amount) AS "实际付款"
           FROM public.biz_dws_eqp_payment_monthly f WHERE 1=1 """ + FILTERS.format(a="f.") + """
           GROUP BY f.period_month ORDER BY f.period_month"""))

# ── 底部：跟踪明细（左）与节点执行（右） ──
TY = MAIN_Y + MAIN_H + 16
BH = H - TY - 24
panel("eqp-panel-detail", "设备采购跟踪明细（按客户原表层级与顺序）", 36, TY, GW, BH)
detail_sql = f"""
SELECT b.seq_no AS "序号",
       concat(CASE b.level_no WHEN 2 THEN '　' WHEN 3 THEN '　　' WHEN 4 THEN '　　　' WHEN 5 THEN '　　　　' WHEN 6 THEN '　　　　　' ELSE '' END, b.task_name) AS "设备名称",
       b.resp_unit AS "责任单位", b.resp_person AS "责任人",
       to_char(b.capability_deadline, 'YYYY-MM-DD') AS "后墙时间",
       b.contract_amount AS "合同金额", b.paid_amount AS "已付款", b.payment_rate AS "付款进度",
       b.current_stage_label AS "当前阶段", b.next_milestone_label AS "下一节点",
       b.overdue_milestone_cnt AS "逾期节点", b.health_label AS "健康状态",
       concat_ws('；', CASE WHEN b.has_amount_conflict THEN '金额与下级汇总不一致' END,
                 CASE WHEN b.data_error_milestone_cnt > 0 THEN '节点无计划有实际' END,
                 CASE WHEN b.is_deadline_after_parent THEN '后墙晚于上级' END) AS "数据核对"
FROM public.biz_ads_eqp_tracking_board b
WHERE 1=1 {FILTERS.format(a='b.')} {HEALTH_FILTER.format(a='b.')}
ORDER BY b.display_order
"""
# 宽度缩到 1240 后去掉批复金额、未付款、下一节点计划三列（批复与未付款可由合同、已付款推得，下一节点计划在甘特明细里看）
cols = [("序号", 48), ("设备名称", 180), ("责任单位", 100), ("责任人", 72), ("后墙时间", 96), ("合同金额", 84),
        ("已付款", 84), ("付款进度", 80), ("当前阶段", 96), ("下一节点", 112), ("逾期节点", 72), ("健康状态", 76),
        ("数据核对", 108)]
add("eqp-detail-table", "table", "设备采购跟踪明细", 52, TY + 60, GW - 32, BH - 76, 30,
    {**TABLE_STYLE, "columns": [{"source": c, "alias": c, "width": w} for c, w in cols],
     "pageSize": 4, "fontSize": 15, "headerFontSize": 15,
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
         "合同金额": {"displayName": "合同金额", "definition": "从最小节点开始累加到上级；上级自己填报的值与下级汇总不一致时以汇总为准，并在“数据核对”列提示", "unit": "万元",
                  "sourceTable": SOURCE, "frequency": FREQ},
     }},
    sql(detail_sql, KPI_BINDINGS, max_rows=2000))

panel("eqp-panel-milestone", "节点执行情况", RX, TY, RW, BH)
add("eqp-milestone-bar", "bar-chart", "节点执行情况", RX + 16, TY + 56, RW - 32, BH - 64, 30,
    {"title": "", "horizontal": True, "stackMode": "stack", "xAxisField": "节点",
     "series": [{"field": "按期完成", "name": "按期完成"}, {"field": "逾期完成", "name": "逾期完成"},
                {"field": "逾期未完成", "name": "逾期未完成"}, {"field": "待完成", "name": "待完成"}],
     "seriesColors": [T["success"], T["warning"], T["danger"], T["info"]], "legend": {"show": True},
     "legendFontSize": 12, "axisFontSize": 13, "compactLayoutPreset": "off",
     "seriesLabelPosition": "none", "xAxisLabelRotate": 0, "xAxisLabelMaxLength": 0,
     "chartPaddingTop": 8, "chartPaddingBottom": 28, "chartPaddingLeft": 12, "chartPaddingRight": 16,
     "titleFontSize": 0, "axisLabelColor": T["text"],
     "metricNote": {"displayName": "节点执行情况", "definition": "7 个标准节点各自的完成与逾期构成",
                    "scope": SCOPE, "sourceTable": SOURCE, "frequency": FREQ}},
    sql("""SELECT p.milestone_label AS "节点", sum(p.on_time_cnt) AS "按期完成", sum(p.done_late_cnt) AS "逾期完成",
           sum(p.overdue_open_cnt) AS "逾期未完成", sum(p.due_soon_cnt + p.pending_cnt) AS "待完成"
           FROM public.biz_dws_eqp_milestone_progress p WHERE 1=1 """ + FILTERS.format(a="p.") + """
           GROUP BY p.milestone_label, p.milestone_seq ORDER BY p.milestone_seq DESC"""))

screen = {
    "schemaVersion": 2,
    "id": "gpmc-eqp-tracking-1014",
    "name": "设备采购项目跟踪驾驶舱",
    "description": "设备采购项目跟踪（客户《项目1014》）：设备层级 × 7 个采购节点的设备甘特、逾期任务详情、资金计划与执行、全层级跟踪明细、节点执行。金额单位万元，状态以当日为基准。",
    "classification": "INTERNAL",
    "width": W,
    "height": H,
    "backgroundColor": T["canvas"],
    "theme": "dark-command",
    "globalVariables": [
        {"key": "rootDeviceNo", "label": "一级设备", "type": "string", "defaultValue": ""},
        {"key": "respUnit", "label": "责任单位", "type": "string", "defaultValue": "", "dependsOn": "rootDeviceNo"},
        {"key": "healthLabel", "label": "健康状态", "type": "string", "defaultValue": ""},
    ],
    "components": components,
}
OUT.write_text(json.dumps(screen, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"wrote {OUT.name}: {len(components)} components")

# 测试环境导入副本与主实例一同生成，避免视觉配置出现两份版本。
test_screen = deepcopy(screen)
for component in test_screen["components"]:
    sql_config = component.get("dataSource", {}).get("sqlConfig")
    if sql_config is not None:
        sql_config["databaseId"] = 1
test_out = OUT.with_name("gpmc-eqp-tracking-1014.test-db1.json")
test_out.write_text(json.dumps(test_screen, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"wrote {test_out.name}: databaseId=1")
