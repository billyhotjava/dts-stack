"""Assemble the planning reference JSON into offline HTML reading pages."""
import hashlib
import html
import json
import os
import re
from collections import Counter
from pathlib import Path

REPO = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
ROOT = REPO / "worklog/v2.2.3/s10/datagovernance"
TOOLS = REPO / "worklog/v2.2.3/s10/_tools/datagovernance"
PAGES = [
    ("01-planning/business-categories-and-domains.json", "business-domains", "业务分类与数据域"),
    ("01-planning/business-processes.json", "business-processes", "业务过程"),
    ("01-planning/warehouse-layers.json", "warehouse-layers", "数仓分层"),
    ("01-planning/data-marts.json", "data-marts", "数据集市"),
    ("01-planning/subject-domains.json", "subject-domains", "主题域"),
    ("06-delivery/content-index.json", "content-index", "内容索引"),
    ("06-delivery/delivery-manifest.json", "delivery-manifest", "交付清单"),
]
BUSINESS = dict(pjm="项目管理", eqp="设备管理", finance="财务管理", patent="专利管理")
TYPE_NAMES = dict(SOURCE="贴源表", DIMENSION="维度表", FACT="明细表", SUMMARY="汇总表", APPLICATION="应用表", TECHNICAL="技术节点")
STATUS = dict(TEST_BASELINE_NOT_APPLIED="基准资料 · 未应用现场", NOT_RUN="未执行", DRAFT="草稿", CURRENT="已确认",
              RETIRED="已退役", PASS="通过", PENDING_PAGE_ACCEPTANCE="待页面验收")
KIND_NAMES = {"model": "模型包", "model-package": "模型包", "support": "辅助资料", "screen": "大屏配置",
              "testdata": "基准数据", "verification": "核对记录"}
EXTRA_SOURCES = ["01-planning/warehouse-planning-scope.json", "01-planning/patent/asset-map.json",
                 "../_tools/datagovernance/reports/warehouse-manual-review.json"]


def esc(value):
    return html.escape(str(value if value is not None else "—"), quote=True)


def code(value):
    return "<code>" + esc(value) + "</code>"


def read(name):
    return json.loads((ROOT / name).read_text(encoding="utf-8"))


def relative(page, target):
    return os.path.relpath(ROOT / target, (ROOT / page).parent).replace(os.sep, "/")


def ref(page, target, label, download=False):
    return '<a href="{}"{}>{}</a>'.format(esc(relative(page, target)), " download" if download else "", esc(label))


def table(headers, rows, kind="", row_ids=None):
    head = "".join('<th scope="col">' + esc(t) + "</th>" for t in headers)
    body = []
    for index, row in enumerate(rows):
        identity = ' id="{}"'.format(esc(row_ids[index])) if row_ids else ""
        body.append("<tr" + identity + ">" + "".join("<td>" + str(cell) + "</td>" for cell in row) + "</tr>")
    return '<div class="table-wrap"><table data-kind="{}" data-record-count="{}"><thead><tr>{}</tr></thead><tbody>{}</tbody></table></div>'.format(
        esc(kind), len(rows), head, "".join(body))


def section(title, body, identity=""):
    return '<section{}><h2>{}</h2>{}</section>'.format(' id="{}"'.format(esc(identity)) if identity else "", esc(title), body)


def note(text):
    return '<div class="callout good"><p>' + esc(text) + "</p></div>"


def artifact(page, target, label=None):
    views = {source: "01-planning/references/" + slug + ".html" for source, slug, _ in PAGES}
    label = label or Path(target).name
    if target in views:
        return ref(page, views[target], label)
    return ref(page, target, label, download=not str(target).endswith(".html"))


def menu(page):
    entries = []
    for _, slug, title in PAGES:
        target = "01-planning/references/" + slug + ".html"
        current = ' aria-current="page"' if target == page else ""
        entries.append('<a href="{}"{}>{}</a>'.format(esc(relative(page, target)), current, esc(title)))
    return '<div class="appendix-submenu" role="group" aria-label="附录资料子菜单">' + "".join(entries) + "</div>"


def main():
    manual = ROOT / "01-planning/index.html"
    original = manual.read_text(encoding="utf-8")
    clean = re.sub(r'<div class="appendix-submenu".*?</div>', "", original, flags=re.S)
    extra_css = """
/* appendix-reference-menu */
.appendix-submenu{border-left:1px solid #456079;margin:3px 0 12px 12px;padding-left:8px}
.sidebar .appendix-submenu a{font-size:12px;padding:4px 8px}.sidebar .appendix-submenu a[aria-current=page]{background:#2a4d6e;color:#fff}
.reference-stats{display:flex;flex-wrap:wrap;gap:12px;margin:16px 0}.reference-stats span{padding:8px 13px;background:#eef4fb;border:1px solid #dce5f0;border-radius:5px}
.reference-meta{font-size:12px;color:#61778e;overflow-wrap:anywhere}.reference-page td code{overflow-wrap:anywhere;white-space:normal}
.reference-page details{margin:14px 0}.reference-page .table-wrap{max-width:100%}
@media(max-width:760px){.sidebar .appendix-submenu{grid-column:1/-1;display:grid;grid-template-columns:repeat(2,minmax(0,1fr));margin-left:0}}
"""
    if "/* appendix-reference-menu */" not in clean:
        clean = clean.replace("</style>", extra_css + "</style>", 1)
    anchor = re.search(r'<a href="#sources">.*?</a>', clean).group(0)
    clean = clean.replace(anchor, anchor + menu("01-planning/index.html"), 1)
    swaps = {str((ROOT / source).resolve()): "01-planning/references/" + slug + ".html" for source, slug, _ in PAGES}
    swaps.update({
        str((ROOT / EXTRA_SOURCES[0]).resolve()): "01-planning/references/content-index.html#planning-acceptance",
        str((ROOT / EXTRA_SOURCES[1]).resolve()): "01-planning/references/business-domains.html#patent-model-mapping",
        str((ROOT / EXTRA_SOURCES[2]).resolve()): "01-planning/references/delivery-manifest.html#manual-review",
    })

    def replace_link(match):
        value = html.unescape(match.group(2))
        target = (manual.parent / value).resolve()
        if str(target) not in swaps:
            return match.group(0)
        return match.group(1) + relative("01-planning/index.html", swaps[str(target)]) + match.group(3)

    clean = re.sub(r'(href=")([^"]+)(")', replace_link, clean)
    # Importable screen/configuration files are downloads, not raw JSON reading pages.
    clean = re.sub(r'<a\b[^>]+href="[^"]+\.json"[^>]*>',
                   lambda match: match.group(0) if re.search(r"\bdownload(?:\s|=|>)", match.group(0))
                   else match.group(0)[:-1] + " download>", clean)
    manual.write_text(clean, encoding="utf-8")
    style = re.search(r"<style>(.*?)</style>", clean, re.S).group(1)
    base_nav = re.search(r'<nav aria-label="文档目录">(.*?)</nav>', clean, re.S).group(1)
    base_nav = re.sub(r'<div class="appendix-submenu".*?</div>', "", base_nav, flags=re.S)
    base_nav = re.sub(r'href="#([^"]+)"', r'href="../index.html#\1"', base_nav)
    sources = {source: read(source) for source, _, _ in PAGES}
    categories = sources[PAGES[0][0]]
    domains = {d["code"]: d["name"] for d in categories["dataDomains"]}
    category_names = {d["code"]: d["name"] for d in categories["businessCategories"]}
    marts = sources[PAGES[3][0]]["items"]
    mart_names = {d["code"]: d["name"] for d in marts}
    subjects = sources[PAGES[4][0]]["items"]
    content_index = sources[PAGES[5][0]]
    delivery = sources[PAGES[6][0]]
    scope = read(EXTRA_SOURCES[0])
    patent = read(EXTRA_SOURCES[1])
    review = read(EXTRA_SOURCES[2])
    records = []
    for source, slug, title in PAGES:
        page = "01-planning/references/" + slug + ".html"
        data = sources[source]
        body = ""
        counts = {}
        if slug == "business-domains":
            counts = dict(businessCategories=len(data["businessCategories"]), dataDomains=len(data["dataDomains"]), domainPackages=len(data["domainPackages"]))
            body += section("业务分类", table(["分类编码", "分类名称", "上级"], [
                [code(d["code"]), esc(d["name"]), code(d.get("parentCode"))] for d in data["businessCategories"]], "businessCategories"))
            body += section("数据域", table(["数据域编码", "名称", "所属业务分类"], [
                [code(d["code"]), esc(d["name"]), esc(category_names.get(d["businessCategoryCode"], d["businessCategoryCode"]))] for d in data["dataDomains"]], "dataDomains"))
            body += section("四个业务分组", table(["业务分组", "包含的数据域", "业务资料"], [
                [esc(d["name"]), "、".join(esc(domains.get(v, v)) + " · " + code(v) for v in d["dataDomainCodes"]),
                 ref(page, "departments/" + d["code"] + "/index.html", "查看部门业务资料")] for d in data["domainPackages"]], "domainPackages"))
            body += section("专利模型归属对照", "<p>下表来自现有专利归属建议，页面选择仍须映射现场实际记录。</p>" + table(
                ["模型", "数据域", "业务过程规划键", "集市 / 主题", "类型"], [
                    [code(d["name"]), code(d.get("dataDomainCode")), code(d.get("businessProcessCode")),
                     code(d.get("dataMartCode")) + " / " + code(d.get("subjectDomainCode")), esc(TYPE_NAMES.get(d["modelType"], d["modelType"]))]
                    for d in patent["models"]], "patentModels"), "patent-model-mapping")
        elif slug == "business-processes":
            counts = {"processes": len(data["items"])}
            body += note("页面“英文缩写”使用 processId；规划键 code 只供对照，不能当作现场记录 ID。")
            body += section("业务过程清单", table(["规划键 code", "页面英文缩写 processId", "中文名称", "所属数据域", "业务分组", "业务说明"], [
                [code(d["code"]), code(d["processId"]), esc(d["name"]), esc(domains.get(d["dataDomainCode"], d["dataDomainCode"])) + " · " + code(d["dataDomainCode"]),
                 esc(BUSINESS.get(d["domainPackage"], d["domainPackage"])), esc(d.get("description", "—"))] for d in data["items"]], "processes"))
        elif slug == "warehouse-layers":
            counts = {"layers": len(data["items"])}
            groups = dict(STAGING="贴源层", COMMON="公共层", APPLICATION="应用层")
            body += section("系统分层清单", table(["编码", "名称", "所属系统类型", "分层归属", "模型对象"], [
                [code(d["code"]), esc(d["name"]), code(d["systemLayerCode"]), esc(groups[d["layerGroup"]]),
                 "、".join(esc(TYPE_NAMES.get(v, v)) for v in d["modelTypes"]) or "技术节点，不计业务模型"] for d in data["items"]], "layers"))
        elif slug == "data-marts":
            counts = {"marts": len(data["items"])}
            body += section("数据集市清单", table(["集市编码", "名称", "所属业务分类", "用途", "服务业务", "所属主题"], [
                [code(d["code"]), esc(d["name"]), "、".join(esc(category_names.get(v, v)) for v in d["businessCategoryCodes"]),
                 esc(d["purpose"]), "、".join(esc(BUSINESS.get(v, v)) for v in d["domainPackages"]),
                 ref(page, "01-planning/references/subject-domains.html#mart-" + d["code"],
                     str(sum(s["dataMartCode"] == d["code"] for s in subjects)) + " 个主题")]
                for d in data["items"]], "marts", ["mart-" + d["code"] for d in data["items"]]))
        elif slug == "subject-domains":
            counts = {"subjects": len(data["items"])}
            for mart in marts:
                selected = [d for d in data["items"] if d["dataMartCode"] == mart["code"]]
                body += section(mart["name"] + " · " + str(len(selected)) + " 个主题", table(
                    ["主题编码", "主题名称", "所属集市", "说明"], [
                        [code(d["code"]), esc(d["name"]), ref(page, "01-planning/references/data-marts.html#mart-" + d["dataMartCode"], mart_names[d["dataMartCode"]]),
                         esc(d.get("description", "—"))] for d in selected], "subjects", ["subject-" + d["code"] for d in selected]), "mart-" + mart["code"])
        elif slug == "content-index":
            counts = dict(registeredFiles=len(data["files"]), workbooks=sum(len(d["excel"]) for d in data["domains"].values()),
                          fixtureRows=sum(d["fixtureRows"] for d in data["domains"].values()),
                          currentScreens=sum("/current/" in s["path"] for d in data["domains"].values() for s in d["screens"]))
            body += section("各业务内容概览", table(["业务", "SQL 节点", "原始工作簿", "基准数据行", "当前大屏", "业务详情"], [
                [esc(BUSINESS[k]), d["sqlModels"], len(d["excel"]), d["fixtureRows"], sum("/current/" in s["path"] for s in d["screens"]),
                 ref(page, "departments/" + k + "/index.html", "查看资料")] for k, d in data["domains"].items()], "contentDomains"))
            body += "<p>配置和数据文件提供下载以便导入；说明文件直接进入阅读页。登记项目的校验和来自现有内容索引。</p>"
            for kind in dict.fromkeys(d["kind"] for d in data["files"]):
                selected = [d for d in data["files"] if d["kind"] == kind]
                body += section(KIND_NAMES.get(kind, kind) + " · " + str(len(selected)) + " 项", table(
                    ["文件", "相对位置", "SHA256"], [
                        [artifact(page, d["path"], ("阅读 " if d["path"].endswith(".html") else "下载 ") + Path(d["path"]).name),
                         code(d["path"]), code(d["sha256"])] for d in selected], "contentFiles"))
            body += section("规划操作验收清单", note("以下保留原有验收状态；文档组装和浏览器检查不表示现场业务操作已通过。") + table(
                ["编号", "场景", "预期结果", "登记状态"], [[code(d["id"]), esc(d["scenario"]), esc(d["expected"]),
                    esc(STATUS.get(d["status"], d["status"]))] for d in scope["acceptance"]], "planningAcceptance"), "planning-acceptance")
        else:
            counts = {"packages": len(data["modelPackages"]), "registeredFiles": len(data["files"]),
                      "canonicalModels": sum(d["canonicalModels"] for d in data["modelPackages"].values())}
            body += "<p>下面为四个现有正式包的登记信息，模型包、原包提交与原构建记录保持原值；当前环境的构建、部署和页面验收另行登记。</p>"
            for domain, package in data["modelPackages"].items():
                metrics = [["SQL 节点", package["models"]], ["可导入模型", package["canonicalModels"]], ["技术节点", package["technicalModels"]],
                           ["ODS 表", package["odsModels"]], ["源快照文件", package["sourceFiles"]], ["外部来源", package["externalSources"]]]
                body += section(BUSINESS[domain], '<p>' + artifact(page, package["package"], "下载正式模型包") + "　" +
                    artifact(page, package["package"] + ".sha256", "下载校验和") + "</p>" +
                    table(["项目", "数量"], [[esc(k), v] for k, v in metrics], "packageMetrics") +
                    '<p class="reference-meta">模型包：' + code(package["package"]) + "<br>SHA256：" + code(package["sha256"]) +
                    "<br>原包源码提交：" + code(package["sourceCommit"]) + "</p>" +
                    ref(page, package["currentSourceDirectory"] + "/index.html", "阅读模型项目说明"))
                evidence = read(package["buildEvidence"])
                commands = evidence.get("commands", [])
                items = []
                for command in commands:
                    if isinstance(command, dict):
                        items.append([code(command.get("command", "—")), esc(command.get("exitCode", "—")),
                                      "、".join(esc(k) + "：" + esc(v) for k, v in command.get("statuses", {}).items()) or "—"])
                body += "<details><summary>原包构建与来源记录</summary>" + table(["项目", "登记值"], [
                    ["原包结构校验", esc(STATUS.get(package["ingestionStructureValidation"], package["ingestionStructureValidation"]))],
                    ["建模工具镜像 ID", code(package["dbtImageId"])],
                    ["原构建记录位置", code(package["buildEvidence"])],
                    ["原记录源码提交", code(evidence.get("sourceCommit", "—"))]], "packageEvidence")
                if items:
                    body += table(["原执行命令", "退出码", "原记录结果"], items, "buildCommands")
                body += "</details>"
            body += section("交付文件登记 · " + str(len(data["files"])) + " 项", table(["文件", "SHA256", "来源"], [
                [artifact(page, d["file"], d["file"]), code(d["sha256"]), code(d.get("origin", "—"))] for d in data["files"]], "deliveryFiles"))
            verification = review.get("verification", {})
            body += section("手册核对记录", table(["核对项目", "结果 / 基线"], [
                ["手册源码对照基线", code(review["baselineCommit"])],
                ["对应规划菜单", str(len(review["menuPaths"])) + " 项"],
                ["保留模型字典", str(review["modelRowsPreserved"]) + " 行"],
                ["模型字典脚本", "保持原样" if review["dictionaryScriptPreserved"] else "已变化"],
                ["文档链接检查", esc(verification.get("documentation", {}).get("status", "未记录"))],
                ["手册菜单与字典浏览器检查", esc(verification.get("browser", {}).get("manualMenusAndDictionary", "未记录"))],
                ["现场业务操作验收", esc(STATUS.get(review["onsiteBusinessAcceptance"], review["onsiteBusinessAcceptance"]))],
            ], "manualReview") + "<details><summary>手册所对照的页面源码</summary>" + table(["文件", "源码 SHA256"],
                [[code(k), code(v)] for k, v in review["sourceFiles"].items()], "manualSources") + "</details>", "manual-review")
        if data.get("note"):
            body += note(data["note"])
        origin = '<p class="reference-meta">资料来源：' + code(source) + "<br>来源 SHA256：" + code(hashlib.sha256((ROOT / source).read_bytes()).hexdigest()) + "</p>"
        sidebar = base_nav.replace('href="../index.html#sources"', 'href="../index.html#sources"')
        parent_anchor = re.search(r'<a href="../index.html#sources">.*?</a>', sidebar).group(0)
        sidebar = sidebar.replace(parent_anchor, parent_anchor + menu(page), 1)
        output = '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>' + esc(title) + ' · 数仓规划资料</title><style>' + style + '</style></head><body class="reference-page">'
        output += '<nav aria-label="返回资料目录" style="padding:12px 24px;background:#edf4ff">' + ref(page, "01-planning/index.html", "← 返回数仓规划操作手册") + "　" + ref(page, "index.html", "数据治理资料总览") + "</nav>"
        output += '<div class="shell"><aside class="sidebar"><div class="brand">DTS · 数仓规划手册</div><p>附录资料 / 阅读详情</p><nav aria-label="文档目录">' + sidebar + '</nav></aside><main id="main">'
        output += '<header class="hero"><div class="eyebrow">附录 B / 基础资料</div><h1>' + esc(title) + '</h1><p>从现有清单组装的阅读视图，供填写与核对使用。</p></header>'
        output += note("基准资料与现场记录分别核对。页面展示不创建规划记录，也不改变构建、部署或业务验收状态。") + body + origin + '<footer>使用浏览器打印即可保存阅读页；原始数据与正式模型包保持不变。</footer></main></div></body></html>\n'
        target = ROOT / page
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(output, encoding="utf-8")
        records.append({"source": source, "html": page, "title": title, "sourceSha256": hashlib.sha256((ROOT / source).read_bytes()).hexdigest(), "recordCounts": counts})
    existing_path = TOOLS / "reports/html-documentation.json"
    existing = json.loads(existing_path.read_text())
    existing["referencePages"] = records
    existing_path.write_text(json.dumps(existing, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    report = {"pages": records, "sourceFiles": {source: hashlib.sha256((ROOT / source).read_bytes()).hexdigest() for source in
              [p[0] for p in PAGES] + EXTRA_SOURCES}, "primaryJsonLinksReplaced": True, "onsiteBusinessOperationsExecuted": False}
    (TOOLS / "reports/planning-reference-pages.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"referencePages": len(records), "sourceFiles": len(report["sourceFiles"])}))


if __name__ == "__main__":
    main()
