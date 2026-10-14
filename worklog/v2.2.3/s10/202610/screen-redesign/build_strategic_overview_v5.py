#!/usr/bin/env python3
"""从 v4 战略总览实例重排生成 v5 改版候选（浅色 / 深色两套，指标与数据完全相同）。

改版依据见同目录 README.md：
- 原实例的 SQL（仅给表名补 public. 前缀）、parameterBindings、metricNote/columnNotes、全局变量逐个按组件 id 复用，不改口径；
- 去掉霓虹装饰，统一为圆角白(深)色面板（shape+title 实现）；表格修正"奇数行白底 + 白字"不可见问题；
- 阅读顺序：顶部导航+筛选 → 左侧综合健康度 + 右侧 5 个关键指标 → 三张趋势/结构图 → 底部异常清单与分类；
- 窄表（质量原因分类）改为柱图，重复口径的"项目状态分布"表并入节点状态饼图，"预警统计"静态示例数据删除，
  按其 SQL 真实列名改为"风险释放汇总"。
原实例 v4/pjm/screen-instances/gpmc-strategic-overview-v4.json 不修改。
"""
import copy
import json
import re
from pathlib import Path

HERE = Path(__file__).resolve().parent
SRC = HERE.parents[1] / "v4" / "pjm" / "screen-instances" / "gpmc-strategic-overview-v4.json"
W, H = 1920, 1080
M, G = 24, 16  # 页边距、面板间距

THEMES = {
    "light": {  # 与 enterprise-light 令牌及 1014 设备采购大屏一致
        "theme": "enterprise-light", "canvas": "#f0f4f8", "header": "#044B8C", "headerText": "#ffffff",
        "headerMuted": "rgba(255,255,255,0.78)", "panel": "#ffffff", "panelBorder": "rgba(148, 163, 184, 0.28)",
        "shadow": "subtle", "text": "#0f172a", "textSecondary": "#334155", "textMuted": "#64748b",
        "accent": "#2563eb", "success": "#059669", "warning": "#d97706", "danger": "#dc2626", "info": "#0891b2",
        "tableHeader": "#e2e8f0", "tableRow": "#ffffff", "tableEvenRow": "#f8fafc", "tableBorder": "rgba(148, 163, 184, 0.24)",
        "navBg": "rgba(255,255,255,0.12)", "navActiveBg": "#ffffff", "navActiveText": "#044B8C",
        "inputBg": "#ffffff", "inputBorder": "#cbd5e1", "dangerSoft": "rgba(220, 38, 38, 0.08)",
        "warningSoft": "rgba(217, 119, 6, 0.10)",
    },
    "dark": {  # 深海军蓝会议室方案，与 enterprise-dark 令牌一致，状态色比原 #115AAD 方案更克制
        "theme": "enterprise-dark", "canvas": "#0b1220", "header": "#0f1b33", "headerText": "#f1f5f9",
        "headerMuted": "rgba(226,232,240,0.70)", "panel": "rgba(22, 32, 52, 0.92)", "panelBorder": "rgba(148, 163, 184, 0.16)",
        "shadow": "none", "text": "#f1f5f9", "textSecondary": "#cbd5e1", "textMuted": "#94a3b8",
        "accent": "#3b82f6", "success": "#10b981", "warning": "#f59e0b", "danger": "#f87171", "info": "#22d3ee",
        "tableHeader": "#1e2a44", "tableRow": "rgba(22, 32, 52, 0.0)", "tableEvenRow": "rgba(148, 163, 184, 0.06)",
        "tableBorder": "rgba(148, 163, 184, 0.14)", "navBg": "rgba(148,163,184,0.10)", "navActiveBg": "#3b82f6",
        "navActiveText": "#ffffff", "inputBg": "#16203a", "inputBorder": "rgba(148,163,184,0.28)",
        "dangerSoft": "rgba(248, 113, 113, 0.14)", "warningSoft": "rgba(245, 158, 11, 0.14)",
    },
}

# 布局网格（单位 px，画布 1920×1080）
HEADER_H = 64
BAR_Y, BAR_H = 76, 44                      # 导航 + 筛选条
ROW1_Y = BAR_Y + BAR_H + 12                # 132
LEFT_W = 440                               # 综合健康度列
RIGHT_X = M + LEFT_W + G                   # 480
RIGHT_W = W - M - RIGHT_X                  # 1416
KPI_H = 132
ROW2_Y = ROW1_Y + KPI_H + G                # 280
ROW2_H = 312
ROW3_Y = ROW2_Y + ROW2_H + G               # 608
ROW3_H = H - M - ROW3_Y                    # 448
PANEL_HEAD = 44                            # section-panel 标题栏高度
PAD = 12


def qualify_sql(comp):
    """服务端按物理表推导大屏密级：表名须带 schema、列别名不能含 %，否则发布报 409「大屏密级无法确定」。"""
    sc = comp.get("dataSource", {}).get("sqlConfig")
    if sc:
        sc["query"] = re.sub(r"\b(FROM|JOIN)\s+(biz_\w+)", r"\1 public.\2", sc["query"], flags=re.I)
        assert not [a for a in re.findall(r'AS "([^"]+)"', sc["query"]) if "%" in a], comp["id"]
    return comp


def build(variant):
    T = THEMES[variant]
    src = json.loads(SRC.read_text(encoding="utf-8"))
    by_id = {c["id"]: c for c in src["components"]}
    comps = []

    def add(cid, ctype, name, x, y, w, h, z, config, data_source=None, actions=None):
        comp = {"id": cid, "type": ctype, "name": name, "x": x, "y": y, "width": w, "height": h,
                "zIndex": z, "locked": False, "visible": True, "config": config}
        if actions is not None:
            comp["actions"] = actions
        if data_source is not None:
            comp["dataSource"] = data_source
        comps.append(comp)

    def reuse(src_id, x, y, w, h, z=20, name=None, **cfg):
        """复用原组件的类型、数据源、metricNote，只替换位置与样式字段。"""
        c = copy.deepcopy(by_id[src_id])
        c.update({"x": x, "y": y, "width": w, "height": h, "zIndex": z})
        if name:
            c["name"] = name
        c["config"].update(cfg)
        comps.append(c)
        return c

    def panel(cid, title, x, y, w, h):
        # 不用 section-panel：前端 screenSpec.ts 的 COMPONENT_TYPES 未收录该类型，normalizeScreenConfig 加载时会丢弃
        add(cid, "shape", title, x, y, w, h, 10, {
            "shapeType": "rect", "fillColor": T["panel"], "borderColor": T["panelBorder"], "borderWidth": 1, "radius": 12})
        add(f"{cid}-title", "title", title, x + 16, y, w - 32, PANEL_HEAD, 30, {
            "text": title, "fontSize": 18, "fontWeight": "700", "color": T["text"], "textAlign": "flex-start"})

    def inner(x, y, w, h):
        """面板内容区（去掉标题栏和内边距）。"""
        return x + PAD, y + PANEL_HEAD, w - 2 * PAD, h - PANEL_HEAD - PAD

    chart_style = {"titleFontSize": 0, "axisFontSize": 14, "axisLabelColor": T["textSecondary"],
                   "chartPaddingTop": 28, "chartPaddingRight": 16, "chartPaddingBottom": 8, "chartPaddingLeft": 8}
    status_colors = [T["success"], T["warning"], T["danger"], T["accent"], "#8b5cf6"]

    def table_style(font=16):
        return {"fontSize": font, "headerFontSize": font, "headerAlign": "left", "headerColor": T["textMuted"],
                "headerBackground": T["tableHeader"], "bodyColor": T["text"], "bodyBackground": T["tableRow"],
                "oddRowBackground": T["tableRow"], "evenRowBackground": T["tableEvenRow"],
                "borderColor": T["tableBorder"], "freezeHeader": True, "enableSort": True}

    # ── 头部 ──
    add("so5-header-bg", "shape", "头部背景", 0, 0, W, HEADER_H, 5,
        {"shapeType": "rect", "fillColor": T["header"], "borderColor": "transparent", "borderWidth": 0, "radius": 0})
    add("gpmc-overview-main-title", "title", "项目运营管理中心", M, 0, 520, HEADER_H, 60,
        {"text": "项目运营管理中心 · 战略总览", "fontSize": 26, "fontWeight": "700", "color": T["headerText"],
         "textAlign": "flex-start"})
    add("so5-header-note", "title", "口径说明", 560, 0, 1080, HEADER_H, 60,
        {"text": "节点/质量/风险按计划月份统计 ｜ 数据每日 01:00 刷新 ｜ 点击指标标题旁 ⓘ 查看口径",
         "fontSize": 14, "fontWeight": "400", "color": T["headerMuted"], "textAlign": "flex-end"})
    add("so5-header-time", "datetime", "时间", W - M - 220, 0, 220, HEADER_H, 60,
        {"format": "YYYY-MM-DD HH:mm", "color": T["headerText"], "fontSize": 15})

    # ── 专题导航（沿用原 6 个入口；v4 原实例未配置跳转 action，此处同样不写无效字段，部署后按真实 screenId 补配）──
    topics = [("overview", "综合态势"), ("execution", "执行监控"), ("quality", "质量跟进"),
              ("tech-state", "技术状态"), ("cost", "成本控制"), ("risk", "风险预警")]
    nav_w, nav_gap = 112, 8
    for i, (key, label) in enumerate(topics):
        x = M + i * (nav_w + nav_gap)
        active = i == 0
        add(f"overview-topic-{key}-bg", "shape", label, x, BAR_Y, nav_w, BAR_H, 50,
            {"shapeType": "rect", "fillColor": T["navActiveBg"] if active else T["panel"],
             "borderColor": T["navActiveBg"] if active else T["panelBorder"], "borderWidth": 1, "radius": 8}, actions=[])
        add(f"overview-topic-{key}-label", "title", label, x, BAR_Y, nav_w, BAR_H, 55,
            {"text": label, "fontSize": 16, "fontWeight": "700" if active else "500",
             "color": T["navActiveText"] if active else T["textSecondary"], "textAlign": "center"}, actions=[])

    # ── 筛选（变量与原实例 globalVariables 一致：dateFrom/dateTo/deptId/projectNo）──
    fstyle = {"labelColor": T["textSecondary"], "inputBackground": T["inputBg"], "inputBorderColor": T["inputBorder"],
              "inputTextColor": T["text"], "optionBackground": T["inputBg"], "optionTextColor": T["text"]}
    add("so5-filter-date", "filter-date-range", "统计周期", 1180, BAR_Y - 7, 360, 58, 65,
        {"label": "统计周期", "startKey": "dateFrom", "endKey": "dateTo", **fstyle})
    add("so5-filter-dept", "filter-select", "事业部/科室", 1552, BAR_Y - 7, 168, 58, 65,
        {"label": "事业部/科室", "variableKey": "deptId", "placeholder": "全部", "optionSourceMode": "data",
         "dataOptionLabelField": "label", "dataOptionValueField": "value", "dataOptionMax": 200, **fstyle},
        {"type": "sql", "sqlConfig": {"databaseId": "{{DATABASE_ID}}", "query": "SELECT DISTINCT d.dept AS label, d.dept AS value FROM biz_dwd_project_node_v2 d WHERE d.dept IS NOT NULL AND d.dept != '' ORDER BY d.dept", "queryTimeoutSeconds": 10, "maxRows": 200}})
    add("so5-filter-project", "filter-select", "项目编号", 1732, BAR_Y - 7, 164, 58, 65,
        {"label": "项目编号", "variableKey": "projectNo", "placeholder": "全部", "optionSourceMode": "data",
         "dataOptionLabelField": "label", "dataOptionValueField": "value", "dataOptionMax": 500, **fstyle},
        {"type": "sql", "sqlConfig": {"databaseId": "{{DATABASE_ID}}", "query": "SELECT DISTINCT d.project_no AS label, d.project_no AS value FROM biz_dwd_project_node_v2 d WHERE d.project_no IS NOT NULL AND d.project_no != '' ORDER BY d.project_no", "queryTimeoutSeconds": 10, "maxRows": 500}})

    # ── 左列：综合健康度（视觉主角）──
    lh = ROW2_Y + ROW2_H - ROW1_Y            # 与右侧 KPI + 图表行等高
    panel("so5-panel-health", "项目综合健康度", M, ROW1_Y, LEFT_W, lh)
    reuse("gpmc-overview-health-gauge", M + PAD, ROW1_Y + PANEL_HEAD, LEFT_W - 2 * PAD, 300, title="")
    sub_w = (LEFT_W - 2 * PAD - 2 * 10) // 3
    sub_y = ROW1_Y + PANEL_HEAD + 300 + 8
    sub_h = ROW1_Y + lh - PAD - sub_y
    for i, sid in enumerate(["gpmc-overview-gauge-progress", "gpmc-overview-gauge-quality", "gpmc-overview-gauge-risk"]):
        reuse(sid, M + PAD + i * (sub_w + 10), sub_y, sub_w, sub_h,
              title=["进度健康度", "质量健康度", "技术状态健康度"][i], titleFontSize=15, valueFontSize=30,
              titleColor=T["textMuted"], valueColor=T["text"], backgroundColor=T["tableEvenRow"])

    # ── 右侧第一行：5 个关键指标；延期、风险用状态色 ──
    kpis = [("gpmc-overview-kpi-total", T["text"]), ("gpmc-overview-kpi-active", T["accent"]),
            ("gpmc-overview-kpi-delay", T["danger"]), ("gpmc-overview-kpi-progress", T["success"]),
            ("gpmc-overview-kpi-risk", T["warning"])]
    kw = (RIGHT_W - 4 * G) // 5
    for i, (kid, color) in enumerate(kpis):
        reuse(kid, RIGHT_X + i * (kw + G), ROW1_Y, kw, KPI_H, titleFontSize=17, valueFontSize=44,
              titleColor=T["textMuted"], valueColor=color, backgroundColor=T["panel"])

    # ── 右侧第二行：三张趋势/结构图 ──
    cw = (RIGHT_W - 2 * G) // 3
    row2 = [("so5-panel-weekly", "月度节点完成趋势", "gpmc-overview-weekly-chart",
             {"seriesColors": [T["success"], T["warning"], T["danger"]]}),
            ("so5-panel-quality-trend", "质量问题闭环趋势", "gpmc-overview-quality-trend",
             {"seriesColors": [T["warning"], T["success"], T["danger"]], "areaStyle": False}),
            ("so5-panel-stage", "节点完成状态构成", "gpmc-overview-stage-chart",
             {"seriesColors": status_colors})]
    for i, (pid, title, cid, extra) in enumerate(row2):
        x = RIGHT_X + i * (cw + G)
        panel(pid, title, x, ROW2_Y, cw, ROW2_H)
        reuse(cid, *inner(x, ROW2_Y, cw, ROW2_H), name=title, title="", **chart_style, **extra)

    # ── 第三行左：延期 TOP5（重点异常，给足宽度展示 10 列）+ 风险释放汇总 ──
    top_w = 1056
    top_h = 300
    panel("so5-panel-delay", "延期节点 TOP5（按延期天数）", M, ROW3_Y, top_w, top_h)
    delay = reuse("gpmc-overview-delay-top", *inner(M, ROW3_Y, top_w, top_h), name="延期节点 TOP5",
                  title="", header=[], enablePagination=False, minColumnWidth=88, **table_style(15))
    delay["config"]["conditionalRules"] = [
        {"columnTitle": "延期天数", "operator": ">=", "value": 30, "color": T["danger"], "background": T["dangerSoft"]},
        {"columnTitle": "延期天数", "operator": ">", "value": 0, "color": T["warning"]},
        {"columnTitle": "风险等级", "operator": "contains", "value": "高", "color": T["danger"]},
        {"columnTitle": "风险等级", "operator": "contains", "value": "中", "color": T["warning"]},
    ]
    rel_y = ROW3_Y + top_h + G
    rel_h = ROW3_Y + ROW3_H - rel_y
    panel("so5-panel-risk-release", "风险释放汇总", M, rel_y, top_w, rel_h)
    rel = reuse("gpmc-overview-alert-table", *inner(M, rel_y, top_w, rel_h), name="风险释放汇总",
                title="", header=[], enablePagination=False, **table_style(16))
    rel["config"].pop("data", None)  # 原"关键里程碑逾期…"为静态示例行，与 SQL 列不符，删除避免误读
    rel["config"]["conditionalRules"] = [
        {"columnTitle": "高风险", "operator": ">", "value": 0, "color": T["danger"]},
        {"columnTitle": "未释放", "operator": ">", "value": 0, "color": T["warning"]},
    ]

    # ── 第三行右：2×2 分类统计（辅助信息）──
    gx = M + top_w + G
    gw = (W - M - gx - G) // 2
    gh = (ROW3_H - G) // 2
    grid = [("so5-panel-risk-rank", "风险等级分布", "gpmc-overview-risk-rank",
             {"seriesColors": [T["danger"], T["warning"], T["success"]]}),
            ("so5-panel-quality-cat", "现存质量问题原因分类", "gpmc-overview-quality-tags", None),
            ("so5-panel-tech", "技术状态变更类别", "gpmc-overview-tech-change",
             {"seriesColors": [T["danger"], T["warning"], T["accent"]]}),
            ("so5-panel-cost", "经费预算执行（万元）", "gpmc-overview-cost-chart",
             {"seriesColors": [T["accent"], T["success"], T["danger"]]})]
    for i, (pid, title, cid, extra) in enumerate(grid):
        x = gx + (i % 2) * (gw + G)
        y = ROW3_Y + (i // 2) * (gh + G)
        panel(pid, title, x, y, gw, gh)
        ix, iy, iw, ih = inner(x, y, gw, gh)
        if cid == "gpmc-overview-quality-tags":
            # 原 288px 宽 8 列表格（设计…其他）不可读；同一 SQL 宽表单行，改为柱图展示，与风险等级分布同一形式
            q = copy.deepcopy(by_id[cid])
            note = q["config"].get("columnNotes")
            q.update({"type": "bar-chart", "name": title, "x": ix, "y": iy, "width": iw, "height": ih, "zIndex": 20})
            q["config"] = {"title": "", **chart_style, "seriesColors": [T["warning"]], "xAxisLabelMaxLength": 4,
                           "metricNote": {"displayName": "现存质量问题原因分类", "definition": "未完成归零的质量问题按原因分类计数",
                                          "scope": "受顶部时间/科室/项目筛选控制", "sourceTable": "质量信息汇总表",
                                          "frequency": "每日 01:00 刷新",
                                          "seriesNotes": [{"name": k, **{f: v[f] for f in ("code", "displayName", "formula", "unit") if f in v}}
                                                          for k, v in (note or {}).items()]}}
            comps.append(q)
        else:
            reuse(cid, ix, iy, iw, ih, name=title, title="", **chart_style, **(extra or {}))

    # 原"经费预算执行"独立标题组件由面板标题取代；原"项目状态分布"表与节点状态饼图 SQL 口径相同，不再重复展示
    dropped = {"gpmc-overview-cost-title", "gpmc-overview-status-table"}
    kept = {c["id"] for c in comps}
    lost = [c["id"] for c in src["components"]
            if c.get("dataSource") and c["id"] not in kept and c["id"] not in dropped]
    assert not lost, f"有数据组件未迁移：{lost}"

    return {
        "schemaVersion": 2,  # 服务端大屏规格版本；v4 模板标的 3 会被当前 analytics 拒绝
        "id": f"gpmc-strategic-overview-v5-{variant}",
        "name": f"GPMC 战略层大屏（改版候选·{'浅色' if variant == 'light' else '深色'}）",
        "description": "由 gpmc-strategic-overview-v4 重排生成：指标口径与 SQL 不变，统一面板/字号/状态色。",
        "classification": src.get("classification"),
        "width": W, "height": H,
        "backgroundColor": T["canvas"],
        "theme": T["theme"],
        "globalVariables": src["globalVariables"],
        "components": [qualify_sql(c) for c in comps],
    }


if __name__ == "__main__":
    for v in THEMES:
        out = HERE / f"gpmc-strategic-overview-v5-{v}.json"
        out.write_text(json.dumps(build(v), ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"写出 {out.name}")
