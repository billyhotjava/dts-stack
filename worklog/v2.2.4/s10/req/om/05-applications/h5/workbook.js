const OM_WORKBOOK_MARKER = "DTS-OM-EXCEL-1";
const OM_WORKBOOK_HEADER_ROW = 2;
const OM_WORKBOOK_DATA_ROW = 3;
const OM_WORKBOOK_REPORT_HEADERS = ["统计年度", "截至月份"];
const OM_WORKBOOK_FIXED_CATEGORIES = new Set([
  "networkWorks",
  "annualTickets",
  "buildAcceptedBySystem",
  "buildAcceptedByQuarter",
  "buildDeliveries",
  "installation",
  "teamHeadcount",
]);

function omWorkbookSheetName(index, label) {
  const safeLabel = label.replace(/[:\\/?*\[\]\u0000-\u001f]/g, " ").replace(/'+$/g, "").trim();
  return (String(index + 1).padStart(2, "0") + " " + safeLabel).slice(0, 31).replace(/'+$/g, "");
}

function writeOmWorkbookDataSheet(marker, key, description, headers, rows, fixedCategories) {
  const sheet = XLSX.utils.aoa_to_sheet([[marker, key], [description], headers, ...rows]);
  sheet["!cols"] = headers.map((header, col) => {
    const displayLength = value => String(value ?? "").replace(/[^\x00-\xff]/g, "xx").length;
    const longest = rows.reduce((length, row) => Math.max(length, displayLength(row[col])), displayLength(header));
    return { wch: Math.max(14, Math.min(56, longest + 4)) };
  });
  if (rows.length && !fixedCategories) {
    sheet["!autofilter"] = {
      ref: XLSX.utils.encode_range({ r: OM_WORKBOOK_HEADER_ROW, c: 0 }, { r: OM_WORKBOOK_HEADER_ROW + rows.length, c: headers.length - 1 }),
    };
  }
  return sheet;
}

function createOmWorkbook(model) {
  const workbook = XLSX.utils.book_new();
  const entries = Object.entries(model.datasets).map(([key, dataset], index) => ({
    key,
    dataset,
    name: omWorkbookSheetName(index, dataset.label),
    fixedCategories: OM_WORKBOOK_FIXED_CATEGORIES.has(key),
  }));
  const indexRows = [
    [OM_WORKBOOK_MARKER + ":guide", "填写说明"],
    ["运维年度工作成果 · Excel 数据模板"],
    ["请在各表第 4 行起替换数据。保留前 3 行、列顺序和工作表标识。"],
    ["填好要更新的工作表即可。删除不需要更新的工作表时，原数据会保留。"],
    ["月份填 1–12，未知值留空。数据单元格请填写数值或文本，公式请先粘贴为值。"],
    ["工作表", "所属专题", "数据内容", "填写方式"],
    ["统计口径", "全域总览", "统计年度及截至月份", "填写第 4 行"],
    ...entries.map(({ name, dataset, fixedCategories }) => [
      name,
      dataset.group || "业务数据",
      dataset.label,
      fixedCategories ? "更新数值或说明，保留首列分类和行顺序" : "可增删数据行，首列需填写",
    ]),
  ];
  const guide = XLSX.utils.aoa_to_sheet(indexRows);
  guide["!cols"] = [{ wch: 39 }, { wch: 20 }, { wch: 46 }, { wch: 46 }];
  for (const [index, [name]] of indexRows.slice(6).entries()) {
    const cell = XLSX.utils.encode_cell({ r: index + 6, c: 0 });
    guide[cell].l = { Target: "#'" + name.replaceAll("'", "''") + "'!A1", Tooltip: "打开工作表" };
  }
  XLSX.utils.book_append_sheet(workbook, guide, "填写说明");
  XLSX.utils.book_append_sheet(workbook, writeOmWorkbookDataSheet(
    OM_WORKBOOK_MARKER + ":report", "report", "填写年度及截至月份。", OM_WORKBOOK_REPORT_HEADERS,
    [[model.report.year, model.report.throughMonth]], true,
  ), "统计口径");
  for (const { key, dataset, name, fixedCategories } of entries) {
    const description = fixedCategories
      ? dataset.label + " · 保留首列分类和行顺序。"
      : dataset.label + " · 从第 4 行起填写。";
    const sheet = writeOmWorkbookDataSheet(
      OM_WORKBOOK_MARKER + ":dataset", key, description,
      dataset.columns.map(column => column.label), dataset.rows, fixedCategories,
    );
    XLSX.utils.book_append_sheet(workbook, sheet, name);
  }
  return XLSX.write(workbook, { bookType: "xlsx", type: "array", compression: true });
}

function omWorkbookCellPresent(cell) {
  if (!cell) return false;
  if (cell.f !== undefined || cell.F !== undefined || cell.t === "e") return true;
  if (cell.t === "z" || cell.v === undefined || cell.v === null) return false;
  return typeof cell.v !== "string" || cell.v.trim().length > 0;
}

function readOmWorkbookCell(sheet, name, row, col, type) {
  const cellAddress = XLSX.utils.encode_cell({ r: row, c: col });
  const cell = sheet[cellAddress];
  if (!omWorkbookCellPresent(cell)) return null;
  const location = name + "!" + cellAddress;
  if (cell.f !== undefined || cell.F !== undefined) {
    throw new Error(location + " 含公式，请粘贴为值后再导入。");
  }

  const value = cell.v;
  if (cell.t === "e" || cell.t === "d" || (typeof value !== "string" && typeof value !== "number")) {
    throw new Error(location + " 不是有效的文本或数值。");
  }
  if (type === "text") return String(value);
  if (type === "month") {
    const match = /^(0?[1-9]|1[0-2])\s*月?$/.exec(String(value).trim());
    if (!match) throw new Error(location + " 应填写 1–12 月。");
    return Number(match[1]);
  }

  const numericValue = String(value).trim();
  if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(numericValue) || !Number.isFinite(Number(numericValue))) {
    throw new Error(location + " 应填写有效数值。");
  }
  return Number(numericValue);
}

function omWorkbookDataRows(sheet, name, columnCount) {
  const rows = new Set();
  for (const address of Object.keys(sheet)) {
    if (address.startsWith("!") || !omWorkbookCellPresent(sheet[address])) continue;
    const { r, c } = XLSX.utils.decode_cell(address);
    if (r < OM_WORKBOOK_HEADER_ROW) continue;
    if (c >= columnCount) throw new Error(name + "!" + address + " 超出模板列，请移除多余数据。");
    if (r >= OM_WORKBOOK_DATA_ROW) rows.add(r);
  }
  return Array.from(rows).sort((left, right) => left - right);
}

function checkOmWorkbookHeaders(sheet, name, headers) {
  headers.forEach((header, col) => {
    if (readOmWorkbookCell(sheet, name, OM_WORKBOOK_HEADER_ROW, col, "text") !== header) {
      const address = XLSX.utils.encode_cell({ r: OM_WORKBOOK_HEADER_ROW, c: col });
      throw new Error(name + "!" + address + " 列名应为「" + header + "」，请使用本大屏下载的模板。");
    }
  });
}

function readOmWorkbookReport(sheet, name) {
  checkOmWorkbookHeaders(sheet, name, OM_WORKBOOK_REPORT_HEADERS);
  const rowNumbers = omWorkbookDataRows(sheet, name, OM_WORKBOOK_REPORT_HEADERS.length);
  if (rowNumbers.length !== 1 || rowNumbers[0] !== OM_WORKBOOK_DATA_ROW) {
    throw new Error(name + " 请在第 4 行填写一条统计年度及截至月份。");
  }
  const year = readOmWorkbookCell(sheet, name, OM_WORKBOOK_DATA_ROW, 0, "number");
  const throughMonth = readOmWorkbookCell(sheet, name, OM_WORKBOOK_DATA_ROW, 1, "month");
  if (!Number.isInteger(year) || year < 1900 || year > 2200) {
    throw new Error(name + "!A4 统计年度应填写 1900–2200 之间的年份。");
  }
  if (throughMonth === null) throw new Error(name + "!B4 请填写截至月份。");
  return { year, throughMonth };
}

function readOmWorkbookDataset(sheet, name, key, dataset) {
  const columns = dataset.columns;
  checkOmWorkbookHeaders(sheet, name, columns.map(column => column.label));
  const rowNumbers = omWorkbookDataRows(sheet, name, columns.length);
  const rows = rowNumbers.map(row => columns.map((column, col) => readOmWorkbookCell(sheet, name, row, col, column.type)));
  for (const [index, row] of rows.entries()) {
    if (row[0] === null) {
      throw new Error(name + "!A" + (rowNumbers[index] + 1) + " 请填写「" + columns[0].label + "」。");
    }
  }
  if (OM_WORKBOOK_FIXED_CATEGORIES.has(key)) {
    const categories = dataset.rows.map(row => row[0]);
    if (rows.length !== categories.length || rows.some((row, index) => row[0] !== categories[index])) {
      throw new Error(name + " 的首列分类及行顺序需要与原模板一致。");
    }
  }
  return { ...dataset, rows };
}

function readOmWorkbook(buffer, currentModel) {
  const bytes = new Uint8Array(buffer);
  if (bytes[0] !== 0x50 || bytes[1] !== 0x4b || bytes[2] !== 0x03 || bytes[3] !== 0x04) {
    throw new Error("请选择本大屏下载的 .xlsx Excel 模板。");
  }
  let workbook;
  try {
    workbook = XLSX.read(bytes, { type: "array", cellDates: true, cellFormula: true, sheetStubs: true });
  } catch (error) {
    throw new Error("无法读取 Excel，请确认文件是可打开的 .xlsx 工作簿。", { cause: error });
  }

  const model = { ...currentModel, datasets: { ...currentModel.datasets } };
  const updatedDatasets = [];
  let reportUpdated = false;
  for (const name of workbook.SheetNames) {
    const sheet = workbook.Sheets[name];
    const marker = readOmWorkbookCell(sheet, name, 0, 0, "text");
    if (marker === OM_WORKBOOK_MARKER + ":guide") continue;
    const key = readOmWorkbookCell(sheet, name, 0, 1, "text");
    if (marker === OM_WORKBOOK_MARKER + ":report" && key === "report") {
      if (reportUpdated) throw new Error("Excel 包含重复的「统计口径」数据表。");
      model.report = readOmWorkbookReport(sheet, name);
      reportUpdated = true;
      continue;
    }
    if (marker !== OM_WORKBOOK_MARKER + ":dataset" || !Object.prototype.hasOwnProperty.call(currentModel.datasets, key)) {
      throw new Error(name + " 不是本大屏的 Excel 模板数据表。请检查第一行工作表标识。");
    }
    if (updatedDatasets.includes(key)) throw new Error("Excel 包含重复的数据表「" + currentModel.datasets[key].label + "」。");
    model.datasets[key] = readOmWorkbookDataset(sheet, name, key, currentModel.datasets[key]);
    updatedDatasets.push(key);
  }
  if (!updatedDatasets.length && !reportUpdated) throw new Error("Excel 中没有可导入的数据表。");
  return { model, updatedDatasets, reportUpdated };
}
