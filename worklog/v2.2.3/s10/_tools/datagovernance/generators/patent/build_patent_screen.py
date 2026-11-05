"""Build the patent screen using the standard finance screen component helpers."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import hashlib
import importlib.util
import json
from pathlib import Path
HERE = ASSETS / "05-applications/patent"
IT = ASSETS
spec = importlib.util.spec_from_file_location("finance_screen_helpers", IT / "../_tools/datagovernance/generators/finance/build_finance_screens.py")
ui = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ui)
TABLE = "public.biz_ads_patent_board"
VARIABLES = ["department", "patentType", "reportYear"]
WHERE = ("WHERE 1=1 [[ AND d.department_name = {{department}} ]] "
         "[[ AND d.patent_type_code = {{patentType}} ]] "
         "[[ AND d.application_year::text = {{reportYear}} ]]")

def apply_font_standard(components):
    """S10DC-216 screen font standard: indicator value 30, chart axis 17, table body and header 16.

    The shared finance helpers keep their own sizes, so the patent screen applies the standard here.
    """
    for item in components:
        cfg = item["config"]
        if item["type"] == "number-card":
            cfg["valueFontSize"] = 30
        elif item["type"] in ("bar-chart", "line-chart"):
            cfg["axisFontSize"] = 17
            for axis in ("xAxis", "yAxis"):
                if isinstance(cfg.get(axis), dict) and "labelFontSize" in cfg[axis]:
                    cfg[axis]["labelFontSize"] = 17
        elif item["type"] == "table":
            cfg["fontSize"] = 16
            cfg["headerFontSize"] = 16
    return components

def build_patent_screen():
    c = ui.header("pat", "专利数据中心", "专利台账 · 申请、授权与数据核对", "")
    c += ui.filter_bar("pat", [
        {"label": "部门", "var": "department",
         "sql": f"SELECT DISTINCT department_name AS label, department_name AS value FROM {TABLE} ORDER BY 1", "width": 220},
        {"label": "专利类型", "var": "patentType",
         "sql": "SELECT patent_type_name AS label, patent_type_code AS value FROM public.dim_patent_type "
                f"WHERE patent_type_code IN (SELECT patent_type_code FROM {TABLE}) ORDER BY type_order", "width": 220},
        {"label": "申请年度", "var": "reportYear",
         "sql": f"SELECT DISTINCT application_year::text AS label, application_year::text AS value FROM {TABLE} "
                "WHERE application_year IS NOT NULL ORDER BY 1 DESC", "width": 200}])
    c += [ui.text("pat-scope-note", "统计口径说明", 40, 112, 1840, 28,
        "统计当前台账；年度筛选按申请日。趋势按申请 / 授权各自发生月份统计，状态不作历史回推。", 14, ui.C["muted"])]
    metrics = [
        ("total", "申请总量", "件", "count(*)", "按专利号取最新接入记录", "筛选范围内的专利台账数量", ui.C["blue"], 0),
        ("granted", "已授权数量", "件", "count(*) filter (where is_authorized)", "授权日有效且非空", "有有效授权日的专利数量", ui.C["green"], 0),
        ("pending", "已受理未授权", "件", "count(*) filter (where is_accepted_pending)", "当前已受理，且未填授权日", "当前状态已受理且无授权日的专利数量", ui.C["orange"], 0),
        ("rate", "授权占比", "%", "round(100.0 * count(*) filter (where is_authorized) / nullif(count(*), 0), 1)",
         "已授权数量 ÷ 申请总量", "同一申请年度范围的授权占比；空范围不返回百分比", ui.C["teal"], 1),
        ("published", "有首次公开日", "件", "count(first_publication_date)", "按首次公开日已填写统计", "填写了有效首次公开日期的专利数量", ui.C["blue"], 0),
        ("quality", "待核对记录", "条", "count(*) filter (where is_quality_issue)", "保留原值，提示日期等疑点", "存在待核对事项的专利记录数，非问题项合计", ui.C["red"], 0),
    ]
    for i, (key, title, unit, expr, caption, definition, color, precision) in enumerate(metrics):
        c += ui.card("pat", key, title, unit, f"SELECT {expr} AS value FROM {TABLE} d {WHERE}",
                     VARIABLES, 30 + i * 315, 152, 295, 122, color, caption, definition, "biz_ads_patent_board", precision)
    panels = [("type", "专利类型分布", 30, 294, 590, 310),
              ("trend", "申请 / 授权月度趋势", 640, 294, 640, 310),
              ("department", "部门申请与授权排行", 1300, 294, 590, 310),
              ("grant-list", "近期授权记录", 30, 624, 590, 392),
              ("application-list", "专利申请明细", 640, 624, 640, 392),
              ("quality-list", "待核对记录", 1300, 624, 590, 392)]
    for key, title, x, y, w, h in panels:
        c += ui.section("pat-" + key, title, x, y, w, h)
    c += [ui.component("pat-type-pie", "pie-chart", "专利类型分布", 46, 346, 558, 246, 20,
        {"title": "", "data": [], "_fieldMapping": {"dimension": "类型", "measures": ["数量"]},
         "seriesColors": [ui.C["blue"], ui.C["teal"], ui.C["orange"], ui.C["gray"]]},
        f"SELECT patent_type_name AS 类型, count(*) AS 数量 FROM {TABLE} d {WHERE} GROUP BY 1 ORDER BY 2 DESC, 1",
        VARIABLES)]
    trend_sql = ("WITH totals AS (SELECT event_month, sum(application_count) AS applications, sum(authorization_count) AS authorizations "
        "FROM public.biz_dws_patent_monthly d " + WHERE + " GROUP BY 1), "
        "bounds AS (SELECT min(event_month) AS start_month, max(event_month) AS end_month FROM totals), "
        "months AS (SELECT generate_series(start_month, end_month, interval '1 month')::date AS month FROM bounds) "
        "SELECT to_char(m.month, 'YYYY-MM') AS 月份, coalesce(t.applications, 0) AS 申请, coalesce(t.authorizations, 0) AS 授权 "
        "FROM months m LEFT JOIN totals t ON m.month = t.event_month ORDER BY m.month")
    c += [ui.component("pat-monthly-trend", "line-chart", "申请授权趋势", 656, 346, 608, 246, 20,
        {"title": "", "xAxisField": "月份", "series": [{"name": "申请", "field": "申请"}, {"name": "授权", "field": "授权"}],
         "xAxisData": [], "smooth": False, "seriesColors": [ui.C["blue"], ui.C["green"]],
         "axisLabelColor": ui.C["muted"], "axisFontSize": 17, "legendFontSize": 13, "chartPaddingBottom": 30},
        trend_sql, VARIABLES)]
    c += [ui.bar("pat-department-ranking", "部门排行", (1316, 346, 558, 246),
        f"SELECT department_name AS 部门, count(*) AS 申请, count(*) filter (where is_authorized) AS 授权 "
        f"FROM {TABLE} d {WHERE} GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 20", VARIABLES,
        "部门", [("申请", "申请"), ("授权", "授权")], [ui.C["blue"], ui.C["green"]], horizontal=True)]
    grant = (f"SELECT to_char(authorization_date, 'YYYY-MM-DD') AS 授权日, patent_no AS 专利号, "
             f"patent_name AS 专利名称, department_name AS 部门 FROM {TABLE} d {WHERE} AND is_authorized "
             "ORDER BY authorization_date DESC, patent_no LIMIT 100")
    application = (f"SELECT to_char(application_date, 'YYYY-MM-DD') AS 申请日, patent_no AS 专利号, patent_name AS 专利名称, "
                   f"patent_type_name AS 类型, patent_status_raw AS 状态 FROM {TABLE} d {WHERE} "
                   "ORDER BY application_date DESC NULLS LAST, patent_no LIMIT 100")
    quality = (f"SELECT patent_no AS 专利号, patent_name AS 专利名称, quality_issue AS 待核对事项 "
               f"FROM {TABLE} d {WHERE} AND is_quality_issue ORDER BY patent_no NULLS LAST, patent_key LIMIT 100")
    for cid, name, box, query, columns in [
        ("pat-grant-table", "近期授权记录", (46, 676, 558, 328), grant,
         [("授权日", "center", 96), ("专利号", "left", 90), ("专利名称", "left", 240), ("部门", "left", 100)]),
        ("pat-application-table", "专利申请明细", (656, 676, 608, 328), application,
         [("申请日", "center", 96), ("专利号", "left", 90), ("专利名称", "left", 230), ("类型", "left", 80), ("状态", "left", 80)]),
        ("pat-quality-table", "待核对记录", (1316, 676, 558, 328), quality,
         [("专利号", "left", 90), ("专利名称", "left", 200), ("待核对事项", "left", 240)])]:
        c += [ui.table(cid, name, box, query, VARIABLES, columns, font=16)]
    c += [ui.text("pat-footer-note", "数据核对说明", 40, 1030, 1840, 28,
        "专利类型按原表四类保留。“待核对”提示不修正原始数据；未提供受理日和期限规则，暂不计算受理超期。", 14, ui.C["muted"])]
    for item in c:
        if "metricNote" in item["config"]:
            item["config"]["metricNote"]["frequency"] = "随专利台账接入及模型构建刷新"
    apply_font_standard(c)
    screen = ui.screen("s10-patent-overview", "专利数据中心", "基于正式专利离线 Excel；类型按原表四类，按专利号取最新记录。",
                       [ui.variable(k, label) for k, label in zip(VARIABLES, ["部门", "专利类型", "申请年度"])], c)
    screen["pages"] = []
    return screen

def main():
    out = HERE / "current"
    out.mkdir(parents=True, exist_ok=True)
    path = out / "s10-patent-overview.json"
    path.write_text(json.dumps(build_patent_screen(), ensure_ascii=False, indent=2) + "\n")
    (out / "SHA256SUMS").write_text(hashlib.sha256(path.read_bytes()).hexdigest() + "  " + path.name + "\n")

if __name__ == "__main__":
    main()
