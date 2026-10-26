"""Derive five colour schemes of the EQP tracking screen from the blue screen delivered on 2026-10-18
(frozen copy in eqp/source/; the S10DC-190 layout of 2026-10-26 is not carried into the examples).

Only colours, panel borders and one chart margin change: 节点执行情况 gets a 32px top margin so its legend no longer
covers the first node. Layout, SQL, variables, data sources and font sizes stay as in the delivered file, so a demo can be imported next to the original and compared. Each scheme picks the built-in
screen theme closest to it, because tooltips, axis split lines and the gantt light/dark mode come from the theme
rather than from component settings. Light schemes must use "glacier": the preview and public pages treat every
other theme as dark and give uncoloured controls (the gantt expand/collapse buttons) white text. Contrast is checked with the WCAG formula before anything is written.

Usage: python3 build_theme_demos.py [--check]
"""
from __future__ import annotations

import copy
import hashlib
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SOURCE = HERE / "eqp" / "source" / "gpmc-eqp-tracking-20261018.json"
OUTPUT = HERE / "eqp"

# Text on panels must reach 4.5:1; status colours (bars, red KPI) must reach 3:1 against the panel they sit on.
MIN_TEXT, MIN_MARK = 4.5, 3.0

SCHEMES = [
    {
        "slug": "1-navy", "label": "深海蓝", "theme": "dark-command",
        "summary": "保留蓝色基调，压暗降饱和；蓝色只留给数据",
        "canvas": "#0A1628", "header": "#0D1B30", "panel": "#10213A", "border": "#1D3354", "raised": "#16304F",
        "text": "#E8EEF7", "muted": "#93A7C3", "value": "#F2F6FC", "alert": "#FF6B5E",
        "input": "#0D1C33", "inputBorder": "#2A4469",
        "normal": "#3E8BFF", "warn": "#F2B33D", "high": "#F0625A",
        "tableBody": "#D5DFEC", "tableEven": "#132744", "tableHover": "#1A3456", "tableBorder": "#1F3757",
        "tableAlert": "#FF8A80", "funding": ["#4F6788", "#36C2F0"],
        "milestone": ["#2FC28A", "#F2B33D", "#F0625A", "#4C6A93"],
    },
    {
        "slug": "2-graphite", "label": "石墨灰", "theme": "titanium",
        "summary": "中性深灰底，彩色只表示状态，适合长时间值守",
        "canvas": "#14171C", "header": "#181C22", "panel": "#1C2027", "border": "#2A2F38", "raised": "#262B34",
        "text": "#ECEEF1", "muted": "#9AA3AF", "value": "#F3F4F6", "alert": "#F26B63",
        "input": "#181C22", "inputBorder": "#343A45",
        "normal": "#4A9EFF", "warn": "#E8B44A", "high": "#EE6A62",
        "tableBody": "#D9DDE3", "tableEven": "#20252D", "tableHover": "#2A303A", "tableBorder": "#2C323C",
        "tableAlert": "#FF8F86", "funding": ["#5D6573", "#4A9EFF"],
        "milestone": ["#3CC48F", "#E8B44A", "#EE6A62", "#5D7390"],
    },
    {
        "slug": "3-teal", "label": "墨青", "theme": "enterprise-dark",
        "summary": "深青绿底，不用蓝色的深色方案",
        "canvas": "#0B1A1C", "header": "#0E2023", "panel": "#11262A", "border": "#1E3B40", "raised": "#183739",
        "text": "#E4F2F0", "muted": "#93B5B0", "value": "#F0F8F7", "alert": "#F2705F",
        "input": "#0E2124", "inputBorder": "#2A4C51",
        "normal": "#26B5A2", "warn": "#EDB04A", "high": "#EE6A5C",
        "tableBody": "#CFE3E0", "tableEven": "#142C30", "tableHover": "#1B383C", "tableBorder": "#21403F",
        "tableAlert": "#FF8E80", "funding": ["#4E6E6E", "#2EC4B0"],
        "milestone": ["#3FCB8E", "#EDB04A", "#EE6A5C", "#4F7477"],
    },
    {
        "slug": "4-light", "label": "浅灰商务", "theme": "glacier",
        "summary": "白卡片浅灰底，适合办公室投影和白天汇报",
        "canvas": "#EDF1F5", "header": "#F6F8FA", "panel": "#FFFFFF", "border": "#DDE3EA", "raised": "#EEF2F7",
        "text": "#1E2833", "muted": "#5A6878", "value": "#16202B", "alert": "#D23F3F",
        "input": "#FFFFFF", "inputBorder": "#C9D3DE",
        "normal": "#2F6FDB", "warn": "#B9800F", "high": "#D84B4B",
        "tableBody": "#2B3746", "tableEven": "#F7F9FC", "tableHover": "#EAF1FC", "tableBorder": "#E2E7EE",
        "tableAlert": "#C93636", "funding": ["#B7C3D1", "#2F6FDB"],
        "milestone": ["#239B6B", "#D99A1E", "#D84B4B", "#9AAEC6"],
    },
    {
        "slug": "5-paper", "label": "暖白纸感", "theme": "glacier",
        "summary": "米白暖灰低饱和，长时间阅读不刺眼",
        "canvas": "#F2EEE7", "header": "#F7F3EC", "panel": "#FFFCF7", "border": "#E5DDD0", "raised": "#F3ECE1",
        "text": "#2C2925", "muted": "#6B645A", "value": "#24211D", "alert": "#B8432F",
        "input": "#FFFCF7", "inputBorder": "#D8CFC1",
        "normal": "#2E6E8E", "warn": "#A87414", "high": "#C2483A",
        "tableBody": "#3A3630", "tableEven": "#FAF6EF", "tableHover": "#F1E9DC", "tableBorder": "#E8E0D3",
        "tableAlert": "#B23A2C", "funding": ["#CDC3B3", "#2E6E8E"],
        "milestone": ["#4B8B5F", "#C48A1C", "#C2483A", "#A9B4B8"],
    },
]

# The delivered 8px lets the legend overlap 档案归档 once the chart has data.
MILESTONE_TOP = 32

PANELS = {"eqp-kpi-panel", "eqp-panel-gantt", "eqp-panel-overdue", "eqp-panel-funding", "eqp-panel-milestone"}
NOTES = {"eqp-header-note", "eqp-legend", "eqp-funding-note"}


def _luminance(color: str) -> float:
    channels = [int(color[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    r, g, b = [c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4 for c in channels]
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(foreground: str, background: str) -> float:
    high, low = sorted((_luminance(foreground), _luminance(background)), reverse=True)
    return (high + 0.05) / (low + 0.05)


def contrast_report(s: dict) -> list[tuple[str, float, float]]:
    """(pair, ratio, required) for every pairing a reader actually sees."""
    pairs = [
        ("正文/面板", s["text"], s["panel"], MIN_TEXT),
        ("说明文字/画布", s["muted"], s["canvas"], MIN_TEXT),
        ("说明文字/面板", s["muted"], s["panel"], MIN_TEXT),
        ("指标数值/面板", s["value"], s["panel"], MIN_TEXT),
        ("表格文字/偶数行", s["tableBody"], s["tableEven"], MIN_TEXT),
        ("表头文字/表头", s["text"], s["raised"], MIN_TEXT),
        ("筛选文字/输入框", s["text"], s["input"], MIN_TEXT),
        ("逾期天数/表格", s["tableAlert"], s["panel"], MIN_TEXT),
        ("逾期指标/面板", s["alert"], s["panel"], MIN_MARK),
        ("正常条形/行", s["normal"], s["panel"], MIN_MARK),
        ("关注条形/行", s["warn"], s["panel"], MIN_MARK),
        ("逾期条形/行", s["high"], s["panel"], MIN_MARK),
    ]
    return [(name, contrast(fg, bg), need) for name, fg, bg, need in pairs]


def apply_scheme(screen: dict, s: dict) -> dict:
    out = copy.deepcopy(screen)
    out["id"] = f"gpmc-eqp-tracking-demo-{s['slug']}"
    out["name"] = f"设备采购项目跟踪驾驶舱（配色{s['slug'][0]}·{s['label']}）"
    out["description"] = f"{screen['description']} 配色示例：{s['label']}，{s['summary']}。"
    out["backgroundColor"] = s["canvas"]
    out["theme"] = s["theme"]
    for c in out["components"]:
        cid, kind, cfg = c["id"], c["type"], c["config"]
        if cid == "eqp-header-bg":
            cfg.update(fillColor=s["header"], borderColor="transparent", borderWidth=0)
        elif cid in PANELS:
            cfg.update(fillColor=s["panel"], borderColor=s["border"], borderWidth=1)
        elif kind == "title":
            cfg["color"] = s["muted"] if cid in NOTES else s["text"]
        elif kind == "datetime":
            cfg["color"] = s["text"]
        elif kind == "filter-select":
            cfg.update(labelColor=s["muted"], inputBackground=s["input"], inputBorderColor=s["inputBorder"],
                       inputTextColor=s["text"], optionBackground=s["panel"], optionTextColor=s["text"])
        elif kind == "number-card":
            cfg.update(titleColor=s["muted"], backgroundColor="transparent",
                       valueColor=s["alert"] if cid == "eqp-kpi-overdue" else s["value"])
        elif kind == "gantt-chart":
            cfg.update(sideTextColor=s["text"], titleColor=s["text"], backgroundColor="transparent",
                       ganttNormalColor=s["normal"], ganttWarnColor=s["warn"], ganttHighColor=s["high"],
                       ganttHeaderBg=s["raised"], ganttRowBg=s["panel"])
        elif kind == "table":
            cfg.update(headerBackground=s["raised"], headerColor=s["text"], bodyColor=s["tableBody"],
                       backgroundColor=s["panel"], bodyBackground=s["panel"], oddRowBackground=s["panel"],
                       evenRowBackground=s["tableEven"], stripeColor=s["tableEven"],
                       rowHoverBackground=s["tableHover"], borderColor=s["tableBorder"])
            for rule in cfg.get("conditionalRules", []):
                rule["color"] = s["tableAlert"]
        elif cid == "eqp-funding-bar":
            cfg.update(seriesColors=list(s["funding"]), axisLabelColor=s["muted"],
                       legend={**cfg.get("legend", {}), "color": s["muted"]})
        elif cid == "eqp-milestone-bar":
            cfg.update(seriesColors=list(s["milestone"]), axisLabelColor=s["muted"],
                       legend={**cfg.get("legend", {}), "color": s["muted"]}, chartPaddingTop=MILESTONE_TOP)
    return out


def unchanged_outside_style(original: dict, derived: dict) -> list[str]:
    """Anything but colours, borders, the milestone margin and identity fields differing from the delivered file is a bug."""
    style = {"fillColor", "borderColor", "borderWidth", "color", "labelColor", "inputBackground", "inputBorderColor",
             "inputTextColor", "optionBackground", "optionTextColor", "titleColor", "valueColor", "backgroundColor",
             "sideTextColor", "ganttNormalColor", "ganttWarnColor", "ganttHighColor", "ganttHeaderBg", "ganttRowBg",
             "headerBackground", "headerColor", "bodyColor", "bodyBackground", "oddRowBackground",
             "evenRowBackground", "stripeColor", "rowHoverBackground", "seriesColors", "axisLabelColor",
             "conditionalRules", "legend"}
    problems = []
    for a, b in zip(original["components"], derived["components"]):
        if {k: v for k, v in a.items() if k != "config"} != {k: v for k, v in b.items() if k != "config"}:
            problems.append(f"{a['id']}: layout or data source changed")
        keys = set(a["config"]) | set(b["config"])
        allowed = style | ({"chartPaddingTop"} if a["id"] == "eqp-milestone-bar" else set())
        for key in sorted(keys - allowed):
            if a["config"].get(key) != b["config"].get(key):
                problems.append(f"{a['id']}.{key} changed")
        if a["id"] == "eqp-milestone-bar" and b["config"].get("chartPaddingTop") != MILESTONE_TOP:
            problems.append(f"{a['id']}.chartPaddingTop not fixed")
        for ra, rb in zip(a["config"].get("conditionalRules", []), b["config"].get("conditionalRules", [])):
            if {k: v for k, v in ra.items() if k != "color"} != {k: v for k, v in rb.items() if k != "color"}:
                problems.append(f"{a['id']}.conditionalRules logic changed")
    if len(original["components"]) != len(derived["components"]):
        problems.append("component count changed")
    for key in ("schemaVersion", "classification", "width", "height", "globalVariables"):
        if original.get(key) != derived.get(key):
            problems.append(f"{key} changed")
    return problems


def main(check_only: bool) -> int:
    original = json.loads(SOURCE.read_text(encoding="utf-8"))
    failed = False
    built = []
    for s in SCHEMES:
        print(f"[{s['slug']}] {s['label']} · theme={s['theme']}")
        for name, ratio, need in contrast_report(s):
            ok = ratio >= need
            failed |= not ok
            print(f"  {'ok ' if ok else 'LOW'} {name:<12} {ratio:5.2f}:1 (>= {need})")
        derived = apply_scheme(original, s)
        for problem in unchanged_outside_style(original, derived):
            failed = True
            print(f"  BUG {problem}")
        built.append((s, derived))
    if failed:
        print("contrast or invariance check failed; nothing written")
        return 1
    if check_only:
        return 0
    OUTPUT.mkdir(exist_ok=True)
    sums = []
    for s, derived in built:
        path = OUTPUT / f"gpmc-eqp-tracking-demo-{s['slug']}.json"
        data = (json.dumps(derived, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        path.write_bytes(data)
        sums.append(f"{hashlib.sha256(data).hexdigest()}  {path.name}")
    (OUTPUT / "SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="utf-8")
    print(f"wrote {len(built)} screens to {OUTPUT}")
    return 0


if __name__ == "__main__":
    sys.exit(main("--check" in sys.argv[1:]))
