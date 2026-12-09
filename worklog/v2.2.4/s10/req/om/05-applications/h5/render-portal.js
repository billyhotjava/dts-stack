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
  for (const button of [templateButton, importButton, saveH5Button]) button.disabled = true;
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
  if (report.updatedAt !== undefined && !/^\d{4}-\d{2}-\d{2}$/.test(report.updatedAt)) throw new Error("数据更新日期应为 YYYY-MM-DD。");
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
    if (view.op === "distinct") value = distinctValues(selected, view.columns[0]).length;
    if (view.op === "countWhere") value = selected.filter(row => parseNumber(row[view.columns[0]]) === view.equals).length;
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
  if (view.kind === "rollup-tree") {
    const total = sumNumbers(dataset.rows.map(row => row[view.column]));
    const root = `${total ?? "—"} ${view.root}`;
    return {
      header: ["汇总", header[0], header[view.column]],
      data: dataset.rows.map(row => [root, `${row[0]} · ${row[view.column] ?? "—"} ${view.unit}`, row[view.column]]),
    };
  }
  if (view.kind === "append-total") {
    const totals = header.map((_, column) => column === 0 ? "合计" : columnTotal(dataset.rows.map(row => row[column])));
    return { header, data: [...dataset.rows, totals] };
  }
  throw new Error(`无法识别「${dataset.label}」的数据绑定。`);
}

function distinctValues(rows, column) {
  return [...new Set(rows.map(row => row[column]).filter(value => value !== null && value !== ""))];
}

/** Sums plain numbers, or "covered／total" pairs part by part. */
function columnTotal(values) {
  const present = values.filter(value => value !== null && value !== "");
  if (!present.length) return null;
  if (present.every(value => parseNumber(value) !== null)) return sumNumbers(present);
  const pairs = present.map(value => /^\s*(\d+(?:\.\d+)?)\s*[／/]\s*(\d+(?:\.\d+)?)\s*$/.exec(String(value)));
  if (pairs.includes(null)) return null;
  const separator = String(present[0]).includes("／") ? "／" : "/";
  return `${sumNumbers(pairs.map(pair => pair[1]))}${separator}${sumNumbers(pairs.map(pair => pair[2]))}`;
}

function templateValue(spec, datasets) {
  const dataset = datasets[spec.dataset];
  if (!dataset) throw new Error(`缺少文字说明使用的数据 ${spec.dataset}。`);
  const rows = dataset.rows;
  switch (spec.op) {
    case "count": return rows.length;
    case "first": return rows[0]?.[spec.column] ?? "—";
    case "distinct": return distinctValues(rows, spec.column).length;
    case "sum": return sumNumbers(rows.map(row => row[spec.column])) ?? "—";
    case "countWhere": return rows.filter(row => parseNumber(row[spec.column]) === spec.equals).length;
    case "list": {
      const items = [];
      for (const row of rows) {
        const value = parseNumber(row[spec.column]);
        if (value !== null && value <= spec.greaterThan) continue;
        const item = value === null ? spec.missingItem : spec.item;
        if (item) items.push(item.replace(/\{(\d+)\}/g, (_, index) => row[Number(index)] ?? ""));
      }
      return items.length ? items.join(spec.separator) + spec.suffix : spec.empty;
    }
    default: throw new Error(`无法识别文字说明的计算方式 ${spec.op}。`);
  }
}

function fillTemplate({ template, values }, model) {
  return template.replace(/\{(\w+)\}/g, (_, name) => String(templateValue(values[name], model.datasets)));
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
  const { _dataset, _view, _text, _format, ...component } = original;
  let config = { ...component.config };
  if (_text) config.text = formatReport(_text, model.report);
  for (const [field, spec] of Object.entries(_format || {})) config[field] = fillTemplate(spec, model);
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
  node.style.setProperty("--metric-color", amount.style.color);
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
const deltaMetrics = new Set(["v3-ov-team-change", "v3-tm-kpi-2"]);
/* h5/v2 restyles the same report through window.OM_THEME; the default build leaves it unset. */
const portalTheme = window.OM_THEME ?? {};
const projectAccents = portalTheme.projectAccents ?? ["#315fc9", "#23877e", "#6952b4"];
const topicColors = portalTheme.topicColors ?? {
  overview: "#315fc9",
  build: "#315fc9",
  security: "#1f8a7a",
  support: "#c27a1c",
  research: "#6952b4",
  team: "#4f6684",
};
const overviewSections = [
  ["v3-ov-range-", "build"],
  ["v3-ov-network-", "support"],
  ["v3-ov-build-", "build"],
  ["v3-ov-security-", "security"],
  ["v3-ov-support-", "support"],
  ["v3-ov-research-", "research"],
  ["v3-ov-team-", "team"],
];
/* Template coordinates (below the old in-canvas header) are laid out again under the masthead. */
const sourceStage = { x: 20, y: 108, width: 1880, height: 952 };
const targetStage = portalTheme.stage ?? { x: 38, y: 136, width: 1844, height: 926 };

function topicFor(pageId, componentId) {
  if (pageId !== "overview") return pageId;
  return overviewSections.find(([prefix]) => componentId.startsWith(prefix))?.[1] ?? "overview";
}

function stageGeometry(component) {
  const scaleX = targetStage.width / sourceStage.width;
  const scaleY = targetStage.height / sourceStage.height;
  const x = targetStage.x + (component.x - sourceStage.x) * scaleX;
  const y = targetStage.y + (component.y - sourceStage.y) * scaleY;
  const right = targetStage.x + (component.x + component.width - sourceStage.x) * scaleX;
  const bottom = targetStage.y + (component.y + component.height - sourceStage.y) * scaleY;
  return { ...component, x: Math.round(x), y: Math.round(y), width: Math.round(right) - Math.round(x), height: Math.round(bottom) - Math.round(y) };
}

function overviewGeometry(component) {
  if (portalTheme.overviewFromTemplate) return component; /* h5/v2 lays the overview out in its build. */
  if (component.id === "v3-ov-build-range") return { ...component, width: 328 };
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

/** Moves each page's headline metric into the first KPI slot. */
function kpiSlots(components) {
  const kpis = components
    .filter(component => component.type === "number-card" && component.y < 212)
    .sort((left, right) => left.x - right.x);
  const primary = kpis.find(component => primaryMetrics.has(component.id));
  if (!primary) return new Map();
  const ordered = [primary, ...kpis.filter(component => component !== primary)];
  return new Map(ordered.map((component, index) => [component.id, { x: kpis[index].x, width: kpis[index].width }]));
}

function decorateReportItem(node, component, topic) {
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
    node.style.background = topicColors[topic];
  }
  if (type === "title") {
    if (/-(p|topic|range|network|team)-title$/.test(id)) node.classList.add("section-heading");
    else if (/^v3-ov-outcome-(note|application)-/.test(id)) {
      node.classList.add(id.startsWith("v3-ov-outcome-note-") ? "outcome-lead" : "outcome-explanation");
      node.title = node.textContent;
    } else if (id.endsWith("-note")) {
      node.classList.add("section-note");
      node.title = node.textContent;
    }
  }
  if (type === "number-card") {
    if (y < 212) {
      node.classList.add("metric--kpi");
      if (primaryMetrics.has(id)) node.classList.add("metric--priority");
    } else if (id.endsWith("-topic-metric")) node.classList.add("metric--topic");
    else if (/^v3-ov-outcome-[0-2]$/.test(id)) node.classList.add("metric--delivery");
    else if (/^(v3|om)-ov-team-/.test(id)) node.classList.add("metric--team");
  }
}

function showDelta(node, config) {
  const value = parseNumber(config.value);
  if (value === null) return;
  const unit = String(config.suffix || "").trim();
  const amount = node.querySelector("strong");
  amount.textContent = value === 0 ? "持平" : `${value > 0 ? "↑" : "↓"} ${Math.abs(value).toLocaleString("zh-CN")} ${unit}`.trim();
  amount.classList.add(value > 0 ? "delta-up" : value < 0 ? "delta-down" : "delta-flat");
}

/** Counts with different units read better as figures than as bars on one axis. */
function drawFigureGrid(node, config) {
  node.classList.add("figure-grid");
  for (const [label, value] of config.data || []) {
    const match = /^(.*?)\s*[（(]([^）)]+)[）)]\s*$/.exec(String(label ?? ""));
    const figure = omAppend(node, "div", "figure");
    omAppend(figure, "span", "figure-label", match ? match[1] : label);
    const amount = omAppend(figure, "strong", "figure-value", parseNumber(value)?.toLocaleString("zh-CN") ?? "—");
    if (match) omAppend(amount, "small", "", match[2]);
  }
}

/** Long tables shrink their rows before falling back to scrolling, so new rows still show on a wall display. */
function fitTable(node) {
  const table = node.querySelector("table");
  if (!table || table.offsetHeight <= node.clientHeight) return;
  const bodyRows = [...table.tBodies[0].rows];
  const baseFont = parseNumber(node.style.fontSize.replace("px", "")) ?? 14;
  for (const [rowHeight, fontDrop, padding] of [[32, 0, "5px 9px"], [28, 1, "4px 8px"], [24, 2, "2px 7px"]]) {
    node.style.fontSize = px(Math.max(11, baseFont - fontDrop));
    node.style.setProperty("--cell-padding", padding);
    for (const row of bodyRows) row.style.height = px(rowHeight);
    if (table.offsetHeight <= node.clientHeight) return;
  }
  node.classList.add("table-wrap--more");
  node.title = `共 ${bodyRows.length} 条，滚动查看`;
}

function renderPresentationHeader(parent, pages, navigate) {
  const header = omAppend(parent, "header", "masthead");
  const top = omAppend(header, "div", "masthead-main");
  const identity = omAppend(top, "div", "masthead-identity");
  const title = omAppend(identity, "h1", "masthead-title");
  const description = omAppend(identity, "p", "masthead-description");
  const period = omAppend(top, "div", "masthead-period");
  const year = omAppend(period, "span", "period-year");
  const months = omAppend(period, "span", "period-months");
  const source = omAppend(period, "span", "period-source");
  const nav = omAppend(header, "nav", "masthead-tabs");
  nav.setAttribute("aria-label", "运维年度工作成果专题");
  const tabs = [...pages.values()].map(target => {
    const tab = omAppend(nav, "button", "masthead-tab", target.name);
    tab.type = "button";
    tab.dataset.pageTarget = target.id;
    tab.style.setProperty("--topic", topicColors[target.id]);
    tab.addEventListener("click", () => navigate(target.id));
    return tab;
  });

  return function update(page, report) {
    const heading = page.components.find(component => component.id.endsWith("-header-title"));
    const subtitle = page.components.find(component => component.id.endsWith("-header-subtitle"));
    title.textContent = heading?.config.text || page.name;
    const caption = subtitle?.config.text?.replace(/^1–\d+ 月 · /, "") || "";
    description.textContent = page.id === "overview" ? caption.split(" · ")[0] : caption;
    description.hidden = !description.textContent;
    header.style.setProperty("--topic", topicColors[page.id]);
    year.textContent = `${report.year} 年度`;
    months.textContent = report.throughMonth === 1 ? "1 月" : `1–${report.throughMonth} 月`;
    source.textContent = report.source === "excel"
      ? `数据更新 ${report.updatedAt || ""}`.trim()
      : "示例数据";
    source.classList.toggle("period-source--sample", report.source !== "excel");
    for (const tab of tabs) {
      if (tab.dataset.pageTarget === page.id) tab.setAttribute("aria-current", "page");
      else tab.removeAttribute("aria-current");
    }
  };
}

function renderDashboard(spec, report, initialPageId = spec.pages[0].id) {
  const pages = new Map(spec.pages.map(page => [page.id, page]));
  canvas.style.width = px(spec.width);
  canvas.style.height = px(spec.height);
  chartInstances.splice(0).forEach(chart => chart.dispose());
  canvas.replaceChildren();
  const updateHeader = renderPresentationHeader(canvas, pages, nextPageId => showPage(nextPageId));
  const body = omAppend(canvas, "div", "presentation-body");

  function scaleCanvas() {
    const availableHeight = Math.max(230, window.innerHeight - toolbar.offsetHeight);
    if (portalTheme.stretch) {
      /* h5/v2 fills the whole window like a published DTS screen, at any aspect ratio and size. */
      frame.style.width = px(window.innerWidth);
      frame.style.height = px(availableHeight);
      canvas.style.transform = `scale(${window.innerWidth / spec.width}, ${availableHeight / spec.height})`;
    } else {
      const fitScale = Math.min(window.innerWidth / spec.width, availableHeight / spec.height);
      const scale = portalTheme.scaleToFit ? fitScale : Math.min(1, fitScale);
      frame.style.width = px(spec.width * scale);
      frame.style.height = px(spec.height * scale);
      canvas.style.transform = `scale(${scale})`;
    }
    help.style.setProperty("--toolbar-offset", px(toolbar.offsetHeight + 8));
  }

  function showPage(nextPageId, focusTab = false) {
    const page = pages.get(nextPageId);
    if (!page) return;
    chartInstances.splice(0).forEach(chart => chart.dispose());
    canvas.dataset.pageId = page.id;
    canvas.style.backgroundColor = page.backgroundColor || spec.backgroundColor;
    updateHeader(page, report);
    const visible = page.components.filter(component =>
      component.visible !== false && !component.id.includes("-header-") && !component.id.includes("-nav-"));
    const slots = kpiSlots(visible);
    const charts = [];
    const fragment = document.createDocumentFragment();
    for (const source of visible) {
      const slot = slots.get(source.id);
      const component = stageGeometry(overviewGeometry(slot ? { ...source, ...slot } : source));
      const topic = topicFor(page.id, source.id);
      const target = component.actions?.find(action => action.type === "drill-view")?.drillViewId;
      const node = place(document.createElement("div"), component);
      if (source.id === "v3-ops-asset-base") drawFigureGrid(node, component.config);
      else switch (component.type) {
        case "shape": drawShape(node, component.config); break;
        case "title": drawLabel(node, component.config); break;
        case "number-card": drawMetric(node, component.config); break;
        case "table": drawTable(node, component.config); break;
        default: charts.push([node, component]);
      }
      if (deltaMetrics.has(source.id)) showDelta(node, component.config);
      decorateReportItem(node, { ...component, y: source.y, height: source.height }, topic);
      if (target && component.type !== "shape") {
        node.setAttribute("role", "button");
        node.tabIndex = 0;
        node.style.cursor = "pointer";
        node.title = `查看${pages.get(target)?.name ?? "专题"}`;
        node.addEventListener("click", () => showPage(target));
        node.addEventListener("keydown", (event) => {
          if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            showPage(target, true);
          }
        });
      }
      fragment.append(node);
    }
    body.replaceChildren(fragment);
    status.textContent = `${page.name} · ${report.year} 年 1–${report.throughMonth} 月 · ${reportDataLabel(report)}`;
    scaleCanvas();
    for (const node of body.querySelectorAll(".table-wrap")) fitTable(node);
    for (const [node, component] of charts) renderOmChart(node, component, chartInstances);
    if (focusTab) canvas.querySelector('.masthead-tab[aria-current="page"]')?.focus({ preventScroll: true });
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
    showImportStatus("更新版 H5 超过 DTS 的 2 MB 导入限制，请减少明细行后重新导入 Excel。", "error");
    return;
  }
  downloadFile(html, "text/html;charset=utf-8", `om-annual-${model.report.year}-updated.html`);
}

function today() {
  const now = new Date();
  return [now.getFullYear(), now.getMonth() + 1, now.getDate()].map(part => String(part).padStart(2, "0")).join("-");
}

function enableLocalTools(initialModel, template) {
  let model = initialModel;
  saveH5Button.disabled = model.report.source !== "excel";

  templateButton.addEventListener("click", () => {
    downloadFile(createOmWorkbook(model), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
      `om-annual-${model.report.year}-template.xlsx`);
  });
  saveH5Button.addEventListener("click", () => downloadUpdatedH5(model));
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
      imported.model.report = { ...imported.model.report, source: "excel", updatedAt: today() };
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
    saveH5Button.disabled = false;
    const datasets = imported.updatedDatasets.length;
    const report = imported.reportUpdated ? "，已更新统计口径" : "";
    showImportStatus(`Excel 已导入，更新 ${datasets} 张数据表${report}。核对无误后下载更新版 H5，在 DTS 中替换原 H5 文件。`, "success");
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
  if (standalone) enableLocalTools(model, template);
} catch (error) {
  showFailure(error);
}
