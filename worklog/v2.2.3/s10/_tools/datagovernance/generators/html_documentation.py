"""Convert the governance reading material to an offline HTML site.
Run in the existing Airflow Python environment (markdown-it-py); no network is used.
The original documentation is recoverable from each page's provenance block.
"""
import base64
import hashlib
import html
import json
import os
import re
from pathlib import Path
from urllib.parse import unquote, urlsplit

from markdown_it import MarkdownIt

REPO = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
ROOT = REPO / "worklog/v2.2.3/s10/datagovernance"
TOOLS = REPO / "worklog/v2.2.3/s10/_tools/datagovernance"
DEPARTMENTS = [
    ("pjm", "项目管理", "项目进度、预算、质量、风险、技术状态与物料协同"),
    ("eqp", "设备管理", "设备采购节点、付款计划与风险跟踪"),
    ("finance", "财务管理", "预算执行、科研经费、个人与合同辅助余额"),
    ("patent", "专利管理", "专利申请、授权、分类与台账核对"),
]
STAGES = [
    ("planning", "01-planning", "数仓规划", "数据域、业务过程、分层与模型归属"),
    ("ingestion", "02-ingestion", "数据接入", "原始表、接入数据及字段对应关系"),
    ("modeling", "03-modeling", "数据建模", "模型说明、项目文件与统计口径"),
    ("quality", "04-quality", "质量核对", "数据画像、质量规则与待核对事项"),
    ("applications", "05-applications", "大屏应用", "当前配置、筛选说明与候选应用"),
    ("delivery", "06-delivery", "交付验收", "正式模型包、来源、校验和与验收记录"),
]
E = lambda value: html.escape(str(value), quote=True)


def relative(page, target):
    return os.path.relpath(ROOT / target, (ROOT / page).parent).replace(os.sep, "/")


def link(page, target, label, **attrs):
    attributes = "".join(' {}="{}"'.format(k.rstrip("_").replace("_", "-"), E(v)) for k, v in attrs.items())
    return '<a href="{}"{}>{}</a>'.format(E(relative(page, target)), attributes, E(label))


def navigation(page, department):
    parts = [link(page, "index.html", "资料总览", class_="nav-home", aria_current="page" if page == "index.html" else "false")]
    for code, name, _ in DEPARTMENTS:
        parts.append('<details data-menu-group{}><summary>{}</summary><div class="nav-items">'.format(
            " open" if code == department else "", link(page, "departments/" + code + "/index.html", name)))
        parts.append(link(page, "departments/" + code + "/index.html", "部门业务概览"))
        for key, _, title, _ in STAGES:
            parts.append(link(page, "departments/" + code + "/index.html#" + key, title))
        parts.append("</div></details>")
    parts.append('<div class="nav-label">公共资料</div>')
    parts.append(link(page, "01-planning/index.html", "数仓规划方案"))
    parts.append(link(page, "guide.html", "资料使用说明"))
    return "".join(parts)


def layout(page, title, body, department=None, source=None):
    label = next((name for code, name, _ in DEPARTMENTS if code == department), "公共资料")
    origin = ""
    if source:
        origin = '<script type="application/json" id="document-source">{}</script>'.format(
            json.dumps(source, ensure_ascii=True).replace("<", "\\u003c"))
    return """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title} · 数据治理业务资料</title>
<link rel="stylesheet" href="{css}"><script src="{js}" defer></script></head>
<body><a class="skip-link" href="#main">跳到正文</a>
<aside class="sidebar" id="sidebar">
<a class="brand" href="{home}"><span class="brand-mark">D</span><span>DTS<span class="brand-sub">数据治理业务资料</span></span></a>
<label class="menu-search"><span>查找菜单</span><input id="menu-filter" type="search" placeholder="部门或治理环节" autocomplete="off"></label>
<nav aria-label="部门与治理环节">{nav}</nav><p id="menu-empty" role="status" hidden>未找到相关菜单</p>
<div class="sidebar-note">按现有部门业务资料分组<br>离线阅读 · 文件直接访问</div></aside>
<div class="workspace"><header class="topbar"><button type="button" class="nav-toggle" aria-controls="sidebar" aria-expanded="false">菜单</button>
<div class="breadcrumbs">{home_link}<span>/</span><span>{label}</span><span>/</span><span>{title}</span></div>
<span class="topbar-tag">业务资料库</span></header>
<main id="main" tabindex="-1">{body}</main>
<footer>资料与实际系统状态分别核对。建表、接入、构建、发布及页面验收以各自记录为准。{guide}</footer></div>{origin}
</body></html>
""".format(title=E(title), css=E(relative(page, "_assets/site.css")), js=E(relative(page, "_assets/site.js")),
           home=E(relative(page, "index.html")), nav=navigation(page, department), label=E(label),
           home_link=link(page, "index.html", "资料总览"), body=body, origin=origin,
           guide=link(page, "guide.html", "使用说明"))


def classify(path):
    return next((code for code, _, _ in DEPARTMENTS if code in Path(path).parts), None)


def document_target(path):
    if path == "README.md":
        return "guide.html"
    if path == "01-planning/README.md":
        return "01-planning/overview.html"
    return str(Path(path).with_name("index.html" if Path(path).name == "README.md" else Path(path).stem + ".html"))


def renderer(page, original, targets):
    parser = MarkdownIt("commonmark", {"html": True, "linkify": False}).enable(["table", "strikethrough"])
    seen = {}

    def heading(tokens, index, options, env):
        title = tokens[index + 1].content
        slug = re.sub(r"[^\w\s-]", "", title.lower()).replace(" ", "-") or "section"
        count = seen.get(slug, 0)
        seen[slug] = count + 1
        tokens[index].attrSet("id", slug + ("-" + str(count) if count else ""))
        return parser.renderer.renderToken(tokens, index, options, env)

    def rewrite(tokens):
        for token in tokens:
            for key in ["href", "src"]:
                value = token.attrGet(key)
                if not value or value.startswith(("#", "http:", "https:", "mailto:", "data:")):
                    continue
                parts = urlsplit(value)
                resolved = (ROOT / original).parent / unquote(parts.path)
                try:
                    dest = resolved.resolve().relative_to(ROOT).as_posix()
                except ValueError:
                    continue
                if dest in targets:
                    dest = targets[dest]
                elif resolved.is_dir():
                    candidate = str(Path(dest) / "index.html")
                    if (ROOT / candidate).is_file() or candidate in targets.values():
                        dest = candidate
                    else:
                        # Directory links become a section in the relevant department overview.
                        dept = classify(dest)
                        stage = next((key for key, folder, _, _ in STAGES if folder in Path(dest).parts), None)
                        if dept and stage:
                            dest = "departments/" + dept + "/index.html#" + stage
                rewritten = relative(page, dest)
                if parts.query:
                    rewritten += "?" + parts.query
                if parts.fragment:
                    rewritten += "#" + parts.fragment
                token.attrSet(key, rewritten)
            if token.children:
                rewrite(token.children)

    parser.renderer.rules["heading_open"] = heading
    return parser, rewrite


def cards(page, values):
    return '<div class="resource-grid">' + "".join(
        '<a class="resource" href="{}"><span>{}</span><span class="resource-arrow" aria-hidden="true">↗</span></a>'.format(
            E(relative(page, target)), E(label)) for target, label in values) + "</div>"


def save(page, contents):
    path = ROOT / page
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(contents, encoding="utf-8")


def main():
    manifest = json.loads((ROOT / "06-delivery/delivery-manifest.json").read_text())
    index = json.loads((ROOT / "06-delivery/content-index.json").read_text())
    for spec in index["domains"].values():
        spec["screens"] = [screen for screen in spec["screens"] if "/current/" in screen["path"]]
    documents = []
    for path in sorted(ROOT.rglob("*.md")):
        raw = path.read_bytes()
        source = path.relative_to(ROOT).as_posix()
        documents.append({"source": source, "html": document_target(source), "sha256": hashlib.sha256(raw).hexdigest(),
                          "base64": base64.b64encode(raw).decode("ascii"), "text": raw.decode("utf-8-sig")})
    if not documents:
        raise SystemExit("No Markdown inputs: conversion is a one-time operation; edit the HTML pages afterwards.")
    targets = {d["source"]: d["html"] for d in documents}
    conversion_records = []
    for doc in documents:
        page = doc["html"]
        parser, rewrite = renderer(page, doc["source"], targets)
        tokens = parser.parse(doc["text"])
        rewrite(tokens)
        content = parser.renderer.render(tokens, parser.options, {})
        if page == "guide.html":
            content = content.replace("当前模型项目与原 ZIP 保持字节一致", "当前模型 SQL、项目配置与原 ZIP 保持字节一致，项目说明以 HTML 提供")
        title = next((t.content for t in tokens if t.type == "inline"), Path(page).stem)
        provenance = {key: doc[key] for key in ["source", "sha256", "base64"]}
        save(page, layout(page, title, '<article class="document">' + content + "</article>", classify(doc["source"]), provenance))
        conversion_records.append({"source": doc["source"], "html": page, "sha256": doc["sha256"]})
    packages = manifest["modelPackages"]
    totals = [
        (sum(p["canonicalModels"] for p in packages.values()), "可导入模型"),
        (sum(p["odsModels"] for p in packages.values()), "接入数据表"),
        (sum(len(v["screens"]) for v in index["domains"].values()), "当前大屏"),
        (sum(v["fixtureRows"] for v in index["domains"].values()), "基准数据行"),
    ]
    home = '<section class="hero"><div class="eyebrow">DATA GOVERNANCE</div><h1>从部门业务，找到治理资料</h1><p>选择部门业务，依次查看规划、接入、模型、质量核对、大屏与交付文件。</p></section>'
    home += '<div class="stats">' + "".join('<div><strong>{}</strong><span>{}</span></div>'.format(n, E(t)) for n, t in totals) + "</div>"
    home += '<section class="section"><div class="section-heading"><h2>部门业务</h2><span>4 个业务分组</span></div><div class="department-grid">'
    for number, (code, name, description) in enumerate(DEPARTMENTS, 1):
        spec, package = index["domains"][code], packages[code]
        home += '<a class="department-card" href="departments/{}/index.html"><span class="department-number">0{}</span><h3>{}</h3><p>{}</p><div class="department-meta">{} 个模型<span>·</span>{} 张大屏</div><span class="enter">查看业务资料 →</span></a>'.format(
            code, number, E(name), E(description), package["canonicalModels"], len(spec["screens"]))
    home += "</div></section>"
    home += '<section class="section"><div class="section-heading"><h2>按治理环节查阅</h2><span>沿用现有文件结构</span></div><div class="workflow-grid">'
    for number, (key, folder, title, description) in enumerate(STAGES, 1):
        target = folder + ("/overview.html" if key == "planning" else "/index.html")
        home += '<a class="workflow-card" href="{}"><span class="step">0{}</span><h3>{}</h3><p>{}</p></a>'.format(E(target), number, E(title), E(description))
    home += '</div></section><div class="callout"><strong>使用顺序</strong><p>先核对模型归属和接入字段，再导入模型、接入业务数据、构建下游模型；最后绑定大屏数据源并逐项验收。</p>' + link("index.html", "guide.html", "阅读完整使用说明 →") + "</div>"
    save("index.html", layout("index.html", "资料总览", home))
    for code, name, description in DEPARTMENTS:
        page = "departments/" + code + "/index.html"
        package, spec = packages[code], index["domains"][code]
        body = '<section class="hero compact"><div class="eyebrow">部门业务资料</div><h1>{}</h1><p>{}</p></section>'.format(E(name), E(description))
        body += '<div class="stats">' + "".join('<div><strong>{}</strong><span>{}</span></div>'.format(n, label) for n, label in [
            (package["canonicalModels"], "可导入模型"), (package["odsModels"], "接入数据表"),
            (len(spec["screens"]), "当前大屏"), (spec["fixtureRows"], "基准数据行")]) + "</div>"
        for number, (key, folder, title, description) in enumerate(STAGES, 1):
            resources = [(d["html"], next((s.lstrip("# ").strip() for s in d["text"].splitlines() if s.startswith("# ")), Path(d["source"]).stem))
                         for d in documents if d["source"].startswith(folder + "/" + code + "/")]
            if key == "planning":
                resources += [("01-planning/index.html", "公共数仓规划方案"),
                              (folder + "/" + code + "/asset-map.json", "业务归属与模型清单")]
            if key == "ingestion":
                resources += [(p, "原始表 · " + Path(p).name) for p in spec["excel"]]
                resources += [(spec.get("excelCsv", {}).get(p, str(Path(p).with_suffix(".csv"))), "接入数据 · " + Path(p).with_suffix(".csv").name) for p in spec["excel"]]
                mapping = ROOT / folder / code / "excel-mapping.json"
                if mapping.is_file():
                    resources.append((mapping.relative_to(ROOT).as_posix(), "Excel 字段映射"))
                converter = ROOT / folder / code / "preparation/node-plan/项目节点计划转换.html"
                if converter.is_file():
                    resources.append((converter.relative_to(ROOT).as_posix(), "设备节点计划转换工具"))
            if key == "modeling":
                resources += [(p.relative_to(ROOT).as_posix(), "模型文件 · " + p.name) for p in sorted((ROOT / folder / code / "dbt/models").rglob("*.sql"))]
            if key == "quality":
                resources += [(p.relative_to(ROOT).as_posix(), "质量规则 · " + p.name) for p in sorted((ROOT / "03-modeling" / code / "dbt/tests").rglob("*.sql"))]
                if not resources:
                    resources.append(("04-quality/index.html", "质量核对指引"))
            if key == "applications":
                resources += [(s["path"], s.get("name", s.get("title", Path(s["path"]).stem))) for s in spec["screens"]]
                drafts = sorted((ROOT / folder / code / "drafts").glob("*.json"))
                resources += [(p.relative_to(ROOT).as_posix(), "候选应用 · " + p.stem) for p in drafts]
            if key == "delivery":
                resources += [(package["package"], "下载正式模型包"), (package["package"] + ".sha256", "模型包 SHA256"),
                              (package["buildEvidence"], "原包构建记录")]
                resources += [("06-delivery/index.html", "交付与验收说明")]
            body += '<section class="section module" id="{}"><div class="section-heading"><h2><span class="step">0{}</span>{}</h2></div><p class="muted">{}</p>{}</section>'.format(
                key, number, E(title), E(description), cards(page, resources))
        save(page, layout(page, name, body, code))
    # Reader entry points are current; the standalone planning design remains intact.
    plan = ROOT / "01-planning/index.html"
    text = plan.read_text()
    banner = '<nav aria-label="返回资料目录" style="padding:12px 24px;background:#edf4ff;color:#2050a3"><a href="../index.html">← 数据治理资料总览</a>　<a href="overview.html">规划资料说明</a></nav>'
    if 'aria-label="返回资料目录"' not in text:
        text = re.sub(r"(<body[^>]*>)", lambda m: m.group(1) + banner, text, count=1)
        plan.write_text(text, encoding="utf-8")
    # Explicitly record the documentation-only presentation change in the current source snapshots.
    for domain, package in packages.items():
        subset = [d for d in conversion_records if d["source"].startswith("03-modeling/" + domain + "/dbt/")]
        package["documentationPresentation"] = subset
        package["sourceSnapshot"] = "formal ZIP source; README presented as HTML with recoverable original bytes; target metadata remains inside ZIP"
    for entry in manifest["files"]:
        if entry["file"] in targets:
            old = entry["file"]
            entry["file"] = targets[old]
            entry["originalDocumentationSha256"] = entry["sha256"]
            entry["sha256"] = hashlib.sha256((ROOT / entry["file"]).read_bytes()).hexdigest()
    (ROOT / "06-delivery/delivery-manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    # Readers and existing fixture checks share the same current document locations.
    for catalog in [ROOT / "06-delivery/content-index.json",
                    TOOLS / "legacy-inputs/catalog/manifest.json",
                    TOOLS / "legacy-inputs/catalog/ods-manifest.json"]:
        data = json.loads(catalog.read_text())
        for entry in data.get("files", []) + data.get("assets", []):
            if entry.get("path") in targets:
                entry["originalDocumentationSha256"] = entry["sha256"]
                entry["path"] = targets[entry["path"]]
                entry["sha256"] = hashlib.sha256((ROOT / entry["path"]).read_bytes()).hexdigest()
        catalog.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for doc in documents:
        (ROOT / doc["source"]).unlink()
    report = {"baselineCommit": "42dd8d88c0ac648d364e79d2c85784f7ea18850b", "documents": conversion_records,
              "departments": [{"code": c, "name": n} for c, n, _ in DEPARTMENTS],
              "originalSourceEncoding": "base64 in each page's document-source JSON; ZIP/SQL/data/screens unchanged"}
    (TOOLS / "reports/html-documentation.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    baseline_path = TOOLS / "tests/business-baseline.json"
    baseline = json.loads(baseline_path.read_text())
    for entry in baseline["files"]:
        if not entry["destination"].startswith(str(ROOT.relative_to(REPO)) + "/"):
            continue
        local = Path(entry["destination"]).relative_to(ROOT.relative_to(REPO)).as_posix()
        if local in targets:
            entry["originalDocumentationSha256"] = entry["sha256"]
            entry["destination"] = str(ROOT.relative_to(REPO) / targets[local])
            entry["sha256"] = hashlib.sha256((ROOT / targets[local]).read_bytes()).hexdigest()
    baseline_path.write_text(json.dumps(baseline, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"converted": len(documents), "departmentPages": 4, "entry": "index.html"}))


if __name__ == "__main__":
    main()
