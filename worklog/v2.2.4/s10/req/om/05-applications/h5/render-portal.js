"use strict";

const frame = document.querySelector("#frame");
const canvas = document.querySelector("#canvas");
const toolbar = document.querySelector("#toolbar");
const status = document.querySelector("#page-status");
const importStatus = document.querySelector("#import-status");
const excelFile = document.querySelector("#excel-file");
const importButton = document.querySelector("#import-excel");
const templateButton = document.querySelector("#download-template");
const saveH5Button = document.querySelector("#download-h5");
const exportButton = document.querySelector("#export-dts");
const dataHelp = document.querySelector("#data-help");
const help = document.querySelector("#help");
const chartInstances = [];
const standalone = window.top === window.self;
const originalPage = standalone ? document.documentElement.cloneNode(true) : null;
document.querySelector("#local-tools").hidden = !standalone;
toolbar.hidden = !standalone;
let resizeCanvas;
window.addEventListener("resize", () => resizeCanvas?.());

function readBlock(id) {
  return JSON.parse(document.getElementById(id).textContent);
}

function showFailure(error) {
  frame.hidden = true;
  for (const button of [templateButton, importButton, saveH5Button, exportButton]) button.disabled = true;
  const failure = document.querySelector("#failure");
  failure.querySelector("p").textContent = error.message;
  failure.hidden = false;
}

function parseNumber(value) {
  if (value === null || value === "" || value === undefined) return null;
  if (typeof value !== "number" && typeof value !== "string") return null;
  const number = Number(value);
  return Number.isFinite(number) ? number : null;
}

function checkData({ report, datasets }) {
  if (!Number.isInteger(report?.year) || report.year < 1900 || report.year > 2200) throw new Error("统计年度应为四位数字。");
  if (!Number.isInteger(report.throughMonth) || report.throughMonth < 1 || report.throughMonth > 12) {
    throw new Error("统计截止月份应为 1–12。");
  }
  if (!datasets || typeof datasets !== "object") throw new Error("缺少业务数据。");
  for (const { label, columns, rows } of Object.values(datasets)) {
    if (!Array.isArray(columns) || !Array.isArray(rows)) throw new Error(`${label}缺少列或数据行。`);
    for (const [index, row] of rows.entries()) {
      if (!Array.isArray(row) || row.length !== columns.length) {
        throw new Error(`${label}第 ${index + 1} 行应有 ${columns.length} 列。`);
      }
      columns.forEach((column, col) => {
        if (row[col] === null || row[col] === "") return;
        if (column.type === "number" && parseNumber(row[col]) === null) {
          throw new Error(`${label}第 ${index + 1} 行的「${column.label}」应为数字。`);
        }
        if (column.type === "month" && !monthNumber(row[col])) {
          throw new Error(`${label}第 ${index + 1} 行的「${column.label}」应为 1–12 月。`);
        }
      });
      const startColumn = columns.findIndex(({ label: name }) => name === "开始月份");
      const acceptedColumn = columns.findIndex(({ label: name }) => name === "验收月份");
      const start = monthNumber(row[startColumn]);
      const accepted = monthNumber(row[acceptedColumn]);
      if (startColumn >= 0 && !start) throw new Error(`${label}第 ${index + 1} 行需要填写开始月份。`);
      if (start && accepted && accepted < start) throw new Error(`${label}第 ${index + 1} 行验收月份早于开始月份。`);
    }
  }
}

function monthNumber(value) {
  const match = /^\s*(0?[1-9]|1[0-2])\s*月?\s*$/.exec(String(value ?? ""));
  return match ? Number(match[1]) : null;
}

function sumNumbers(values) {
  const numbers = values.map(parseNumber);
  return !numbers.length || numbers.includes(null) ? null : numbers.reduce((sum, number) => sum + number, 0);
}

function applyView(dataset, view, report) {
  const header = dataset.columns.map(({ label }) => label);
  if (!view) return { header, data: dataset.rows };
  if (view.kind === "network-chart" || view.kind === "network-table") {
    const forTable = view.kind === "network-table";
    const rows = view.labels ? view.labels.map(label => dataset.rows.find(row => row[0] === label)).filter(Boolean) : dataset.rows;
    return {
      header: forTable ? ["完成事项", "B 网", "N 网", "A 网", "合计"] : ["工作项与完成合计", "B 网", "N 网", "A 网"],
      data: rows.map(([label, unit, b, n, a]) => {
        const total = sumNumbers([b, n, a]);
        return forTable
          ? [`${label}（${unit}）`, b, n, a, total]
          : [`${label} · ${total === null ? "待补数据" : `${total}${unit}`}`, b, n, a];
      }),
    };
  }
  if (view.kind === "metric") {
    const selected = view.match !== undefined
      ? dataset.rows.filter(row => row[0] === view.match)
      : view.rows ? view.rows.map(index => dataset.rows[index]).filter(Boolean) : dataset.rows;
    const values = selected.flatMap(row => (view.columns || []).map(index => row[index]));
    let value = sumNumbers(values);
    if (view.op === "count") value = selected.length;
    if (view.op === "subtract") {
      const [first, second] = view.columns.map(column => sumNumbers(selected.map(row => row[column])));
      value = first === null || second === null ? null : first - second;
    }
    return { header: view.header, data: [[view.label, value]] };
  }
  if (view.kind === "select") {
    const rows = view.rows ? view.rows.map(index => dataset.rows[index]).filter(Boolean) : dataset.rows;
    const columns = view.columns || header.map((_, index) => index);
    return { header: view.header || columns.map(index => header[index]), data: rows.map(row => columns.map(index => row[index])) };
  }
  if (view.kind === "monthly-count") {
    const [monthColumn, valueColumn] = view.columns;
    const valuesByMonth = Array.from({ length: 12 }, () => []);
    for (const row of dataset.rows) {
      const month = monthNumber(row[monthColumn]);
      if (month) valuesByMonth[month - 1].push(row[valueColumn]);
    }
    let running = 0;
    return { header: view.header, data: valuesByMonth.map((values, index) => {
      const month = index + 1;
      const count = month <= report.throughMonth ? (values.length ? sumNumbers(values) : 0) : null;
      running = sumNumbers([running, count]);
      return [`${month}月`, count, running];
    }) };
  }
  if (view.kind === "cumulative") {
    let running = 0;
    return { header: view.header, data: dataset.rows.map(row => {
      running = sumNumbers([running, row[1]]);
      return [...row, running];
    }) };
  }
  throw new Error(`无法识别「${dataset.label}」的数据绑定。`);
}

function formatReport(text, report) {
  return String(text)
    .replaceAll("{year}", report.year)
    .replaceAll("{throughMonth}", report.throughMonth)
    .replace("示例数据", report.source === "excel" ? "导入数据" : "示例数据");
}

function reportDataLabel(report) {
  return report.source === "excel" ? "Excel 数据" : "示例数据";
}

function hydrateComponent(original, model) {
  const { _dataset, _view, _text, ...component } = original;
  let config = { ...component.config };
  if (_text) config.text = formatReport(_text, model.report);
  if (_dataset) {
    const dataset = model.datasets[_dataset];
    if (!dataset) throw new Error(`缺少「${component.name}」使用的数据 ${_dataset}。`);
    if (_view?.kind === "text") {
      config.text = String(dataset.rows[_view.row]?.[_view.column] ?? "—");
    } else {
      config = { ...config, ...applyView(dataset, _view, model.report), staticEditMode: "json" };
      if (component.type === "number-card") config.value = parseNumber(config.data[0]?.[1]);
    }
  }
  return { ...component, config };
}

function materializeTemplate(template, model) {
  const pages = template.pages.map(page => ({
    ...page,
    components: page.components.map(component => hydrateComponent(component, model)),
  }));
  return {
    ...template.screen,
    components: pages[0].components,
    pages,
  };
}

function px(value, fallback = 0) {
  const number = parseNumber(value);
  return `${number ?? fallback}px`;
}

function place(node, component) {
  node.classList.add("item");
  node.dataset.componentId = component.id;
  node.style.left = px(component.x);
  node.style.top = px(component.y);
  node.style.width = px(component.width);
  node.style.height = px(component.height);
  node.style.zIndex = component.zIndex;
  return node;
}

function drawShape(node, config) {
  node.style.background = config.fillColor || "transparent";
  node.style.border = `${px(config.borderWidth)} solid ${config.borderColor || "transparent"}`;
  node.style.borderRadius = px(config.radius);
}

function drawLabel(node, config) {
  node.classList.add("label");
  node.textContent = config.text ?? "";
  node.style.color = config.color || "#1e293b";
  node.style.fontSize = px(config.fontSize, 16);
  node.style.fontWeight = config.fontWeight || "400";
  node.style.justifyContent = ["center", "flex-end"].includes(config.textAlign) ? config.textAlign : "flex-start";
  node.style.textAlign = config.textAlign === "center" ? "center" : config.textAlign === "flex-end" ? "right" : "left";
}

function drawMetric(node, config) {
  node.classList.add("metric");
  node.style.background = config.backgroundColor || "transparent";
  node.style.border = `${px(config.borderWidth)} solid ${config.borderColor || "transparent"}`;
  node.style.borderRadius = px(config.borderRadius, 10);
  const label = document.createElement("span");
  label.style.fontSize = px(config.titleFontSize, 15);
  label.style.color = config.titleColor || "#475569";
  label.textContent = config.title;
  const amount = document.createElement("strong");
  amount.style.fontSize = px(config.valueFontSize, 26);
  amount.style.color = config.valueColor || "#284b99";
  const number = parseNumber(config.value);
  const digits = Number.isInteger(config.precision) ? Math.max(0, Math.min(config.precision, 4)) : 0;
  amount.textContent = number === null ? "—" : `${config.prefix || ""}${number.toLocaleString("zh-CN", {
    minimumFractionDigits: digits, maximumFractionDigits: digits,
  })}${config.suffix || ""}`;
  node.append(label, amount);
}

function drawTable(node, config) {
  node.classList.add("table-wrap");
  node.style.setProperty("--grid", config.borderColor || "#e2e8f0");
  node.style.setProperty("--table-header", config.headerBackground || "#eff6ff");
  node.style.setProperty("--table-heading-text", config.headerColor || "#1e293b");
  node.style.setProperty("--odd-row", config.oddRowBackground || "#fff");
  node.style.setProperty("--even-row", config.evenRowBackground || "#f8faff");
  node.style.setProperty("--hover-row", config.rowHoverBackground || "#edf3ff");
  node.style.color = config.bodyColor || "#334155";
  node.style.fontSize = px(config.fontSize, 14);
  const table = document.createElement("table");
  const header = config.header || [];
  const columns = header.map((key, index) => config.columns?.find(column =>
    column.key === key || String(column.source ?? "") === String(index)));
  const widths = columns.map(column => parseNumber(column?.width) || 100);
  const totalWidth = sumNumbers(widths) || 1;
  const group = document.createElement("colgroup");
  widths.forEach(width => {
    const column = document.createElement("col");
    column.style.width = `${100 * width / totalWidth}%`;
    group.append(column);
  });
  table.append(group);
  const heading = table.createTHead().insertRow();
  heading.style.height = px(config.headerRowHeight, 36);
  heading.style.fontSize = px(config.headerFontSize, 14);
  header.forEach((cell, index) => {
    const th = document.createElement("th");
    th.scope = "col";
    th.textContent = columns[index]?.label || columns[index]?.alias || cell;
    th.style.textAlign = columns[index]?.align || "left";
    heading.append(th);
  });
  const body = table.createTBody();
  for (const row of config.data || []) {
    const tr = body.insertRow();
    tr.style.height = px(config.rowHeight, 36);
    header.forEach((key, index) => {
      const td = tr.insertCell();
      td.style.textAlign = columns[index]?.align || "left";
      td.textContent = row[index] ?? "—";
      const rule = config.conditionalRules?.find(item => item.columnKey === key && item.operator === "=" && String(row[index]) === String(item.value));
      if (rule) {
        td.style.color = rule.color || "";
        td.style.background = rule.background || "";
        td.style.fontWeight = rule.fontWeight || "";
      }
    });
  }
  if (!body.rows.length) {
    const cell = body.insertRow().insertCell();
    cell.colSpan = Math.max(1, header.length);
    cell.textContent = "暂无记录";
    cell.style.textAlign = "center";
  }
  node.append(table);
}

const primaryMetrics = new Set([
  "v3-ov-kpi-5", "v3-bd-kpi-2", "v3-sec-kpi-1", "v3-ops-kpi-1", "v3-lan-kpi-4", "v3-tm-kpi-1",
]);
const projectAccents = ["#315fc9", "#23877e", "#6952b4"];

function presentationGeometry(component) {
  if (component.id === "v3-ov-build-range") return { ...component, width: 328 };
  if (component.id === "v3-ov-build-ring-label") return { ...component, x: 124 };
  const project = /^v3-ov-outcome-(?:(bg|note|application)-)?([0-2])$/.exec(component.id);
  if (!project) return component;
  const left = 390 + 249 * Number(project[2]);
  switch (project[1]) {
    case "bg": return { ...component, x: left, y: 296, width: 235, height: 267 };
    case "note": return { ...component, x: left + 17, y: 398, width: 201, height: 72 };
    case "application": return { ...component, x: left + 17, y: 469, width: 201, height: 64 };
    default: return { ...component, x: left + 17, y: 311, width: 201, height: 79 };
  }
}

function decorateReportItem(node, component) {
  const { id, type, y, height } = component;
  const outcome = /^v3-ov-outcome-bg-([0-2])$/.exec(id);
  if (outcome) {
    node.classList.add("outcome-module");
    node.style.setProperty("--project-accent", projectAccents[Number(outcome[1])]);
  } else if (type === "shape" && id.endsWith("-bg") && (height >= 260 || id === "v3-ov-team-bg")) {
    node.classList.add("report-panel");
    if (["v3-ov-range-bg", "v3-bd-gantt-p-bg"].includes(id)) node.classList.add("report-panel--hero");
  } else if (type === "shape" && /-(accent|p-bar)$/.test(id)) {
    node.classList.add("report-accent");
  }
  if (type === "title") {
    if (/-(p|topic|range|network|team)-title$/.test(id)) node.classList.add("section-heading");
    else if (/^v3-ov-outcome-(note|application)-/.test(id)) {
      node.classList.add(id.startsWith("v3-ov-outcome-note-") ? "outcome-lead" : "outcome-explanation");
      node.title = node.textContent;
    } else if (id === "v3-ov-build-ring-label") node.classList.add("donut-label");
    else if (id.endsWith("-note")) node.classList.add("section-note");
  }
  if (type === "number-card") {
    if (y < 212) {
      node.classList.add("metric--kpi");
      if (primaryMetrics.has(id)) node.classList.add("metric--priority");
    } else if (id.endsWith("-topic-metric")) node.classList.add("metric--topic");
    else if (/^v3-ov-outcome-[0-2]$/.test(id)) node.classList.add("metric--delivery");
    else if (id.startsWith("v3-ov-team-")) node.classList.add("metric--team");
  }
}

function renderPresentationHeader(parent, page, pages, report, navigate) {
  const header = omAppend(parent, "header", "masthead");
  const top = omAppend(header, "div", "masthead-main");
  const identity = omAppend(top, "div", "masthead-identity");
  const heading = page.components.find(component => component.id.endsWith("-header-title"));
  const description = page.components.find(component => component.id.endsWith("-header-subtitle"));
  omAppend(identity, "h1", "masthead-title", heading?.config.text || page.name);
  const caption = description?.config.text?.replace(/^1–\d+ 月 · /, "");
  const subtitle = page.id === "overview" ? caption?.split(" · ")[0] : caption;
  if (subtitle) omAppend(identity, "p", "masthead-description", subtitle);
  const period = omAppend(top, "div", "masthead-period");
  omAppend(period, "span", "period-year", `${report.year} 年度`);
  omAppend(period, "span", "period-months", report.throughMonth === 1 ? "1 月" : `1–${report.throughMonth} 月`);
  omAppend(period, "span", "period-source", report.source === "excel" ? "导入数据" : "示例数据");

  const nav = omAppend(header, "nav", "masthead-tabs");
  nav.setAttribute("aria-label", "运维年度工作成果专题");
  for (const target of pages.values()) {
    const tab = omAppend(nav, "button", "masthead-tab", target.name);
    tab.type = "button";
    tab.dataset.pageTarget = target.id;
    if (target.id === page.id) tab.setAttribute("aria-current", "page");
    tab.addEventListener("click", () => navigate(target.id, true));
  }
}

function renderDashboard(spec, report, initialPageId = spec.pages[0].id) {
  const pages = new Map(spec.pages.map(page => [page.id, page]));
  canvas.style.width = px(spec.width);
  canvas.style.height = px(spec.height);
  let pageId = spec.pages[0].id;

  function scaleCanvas() {
    const availableHeight = Math.max(230, window.innerHeight - toolbar.offsetHeight);
    const scale = Math.min(1, window.innerWidth / spec.width, availableHeight / spec.height);
    frame.style.width = px(spec.width * scale);
    frame.style.height = px(spec.height * scale);
    canvas.style.transform = `scale(${scale})`;
    help.style.setProperty("--toolbar-offset", px(toolbar.offsetHeight + 8));
  }

  function showPage(nextPageId, moveFocus = false) {
    const page = pages.get(nextPageId);
    if (!page) return;
    chartInstances.splice(0).forEach(chart => chart.dispose());
    pageId = page.id;
    canvas.dataset.pageId = pageId;
    canvas.style.backgroundColor = page.backgroundColor || spec.backgroundColor;
    canvas.replaceChildren();
    const charts = [];
    const fragment = document.createDocumentFragment();
    renderPresentationHeader(fragment, page, pages, report, showPage);
    const body = omAppend(fragment, "div", "presentation-body");
    for (const source of page.components) {
      if (source.visible === false || source.id.includes("-header-") || source.id.includes("-nav-")) continue;
      const component = presentationGeometry(source);
      const target = component.actions?.find(action => action.type === "drill-view")?.drillViewId;
      const node = place(document.createElement("div"), component);
      switch (component.type) {
        case "shape": drawShape(node, component.config); break;
        case "title": drawLabel(node, component.config); break;
        case "number-card": drawMetric(node, component.config); break;
        case "table": drawTable(node, component.config); break;
        default: charts.push([node, component]);
      }
      decorateReportItem(node, component);
      if (target && component.type !== "shape") {
        node.setAttribute("role", "button");
        node.tabIndex = 0;
        node.style.cursor = "pointer";
        node.addEventListener("click", () => showPage(target, true));
        node.addEventListener("keydown", (event) => {
          if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            showPage(target, true);
          }
        });
      }
      body.append(node);
    }
    canvas.append(fragment);
    status.textContent = `${page.name} · ${report.year} 年 1–${report.throughMonth} 月 · ${reportDataLabel(report)}`;
    scaleCanvas();
    for (const [node, component] of charts) renderOmChart(node, component, chartInstances);
    if (moveFocus) canvas.querySelector('[aria-current="page"]')?.focus({ preventScroll: true });
  }

  resizeCanvas = scaleCanvas;
  showPage(initialPageId);
}

function downloadFile(contents, type, filename) {
  const artifact = new Blob([contents], { type });
  const url = URL.createObjectURL(artifact);
  const download = document.createElement("a");
  download.href = url;
  download.download = filename;
  document.body.append(download);
  download.click();
  download.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function showImportStatus(message, kind) {
  importStatus.hidden = false;
  importStatus.dataset.kind = kind;
  importStatus.textContent = message;
  resizeCanvas?.();
}

function downloadUpdatedH5(model) {
  originalPage.querySelector("#om-data").textContent = "\n" + JSON.stringify(model, null, 2).replace(/</g, "\\u003c") + "\n";
  const html = "<!DOCTYPE html>\n" + originalPage.outerHTML;
  const importSize = new TextEncoder().encode(JSON.stringify({ components: [{ config: { html } }] })).byteLength;
  if (importSize + 4096 > 2 * 1024 * 1024) {
    showImportStatus("更新版 H5 超过 DTS 的导入大小限制。请减少明细行，或导出 DTS 大屏 JSON。", "error");
    return;
  }
  downloadFile(html, "text/html;charset=utf-8", `om-annual-${model.report.year}-updated.html`);
}

function enableLocalTools(initialModel, template, initialSpec) {
  let model = initialModel;
  let spec = initialSpec;
  saveH5Button.disabled = model.report.source !== "excel";

  templateButton.addEventListener("click", () => {
    downloadFile(createOmWorkbook(model), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
      `om-annual-${model.report.year}-template.xlsx`);
  });
  saveH5Button.addEventListener("click", () => downloadUpdatedH5(model));
  exportButton.addEventListener("click", () => {
    downloadFile(JSON.stringify(spec, null, 2), "application/json", `om-annual-${model.report.year}.json`);
  });
  importButton.addEventListener("click", () => excelFile.click());
  excelFile.addEventListener("change", async () => {
    const [file] = excelFile.files;
    excelFile.value = "";
    if (!file || importButton.disabled) return;
    importButton.disabled = true;
    showImportStatus("正在读取 Excel…", "pending");
    let imported;
    let nextSpec;
    try {
      if (!/\.xlsx$/i.test(file.name)) throw new Error("请选择 .xlsx 格式的模板文件。");
      imported = readOmWorkbook(await file.arrayBuffer(), model);
      imported.model.report = { ...imported.model.report, source: "excel" };
      checkData(imported.model);
      nextSpec = materializeTemplate(template, imported.model);
    } catch (error) {
      showImportStatus(`导入失败，已保留当前数据。${error.message}`, "error");
      return;
    } finally {
      importButton.disabled = false;
    }
    renderDashboard(nextSpec, imported.model.report, canvas.dataset.pageId);
    model = imported.model;
    spec = nextSpec;
    saveH5Button.disabled = false;
    const datasets = imported.updatedDatasets.length;
    const report = imported.reportUpdated ? "，已更新统计口径" : "";
    showImportStatus(`Excel 已导入，更新 ${datasets} 张数据表${report}。请下载更新版 H5 或导出 DTS 大屏。`, "success");
  });
}

dataHelp.addEventListener("click", () => {
  help.hidden = !help.hidden;
  dataHelp.setAttribute("aria-expanded", String(!help.hidden));
});
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !help.hidden) dataHelp.click();
});

try {
  const model = readBlock("om-data");
  const template = readBlock("om-template");
  checkData(model);
  const spec = materializeTemplate(template, model);
  renderDashboard(spec, model.report);
  if (standalone) enableLocalTools(model, template, spec);
} catch (error) {
  showFailure(error);
}
