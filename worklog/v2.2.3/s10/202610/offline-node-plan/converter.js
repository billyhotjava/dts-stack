(function (root, factory) {
  'use strict';
  if (typeof module === 'object' && module.exports) {
    module.exports = factory(require('./vendor/xlsx.full.min.js'));
  } else {
    root.NodePlanConverter = factory(root.XLSX);
  }
})(typeof globalThis !== 'undefined' ? globalThis : this, function (XLSX) {
  'use strict';

  const SOURCE_SHEET = '项目节点计划';
  const TARGET_SHEET = '项目节点计划-导入';
  const HEADERS = ['序号', '设备编号', '设备名称', '节点名称', '计划完成时间', '实际完成时间'];
  const NODES = ['发布公示', '完成招标', '合同签署', '设备到货', '设备测试投入使用', '设备验收', '档案归档'];
  const MAX_DEVICES = 10000;
  const MAX_BYTES = 20 * 1024 * 1024;
  const DAY_MS = 86400000;

  class ConversionError extends Error {
    constructor(message, issues) {
      super(message);
      this.name = 'ConversionError';
      this.issues = issues || [];
    }
  }

  function isBlank(value) {
    return value === undefined || value === null || (typeof value === 'string' && value.trim() === '');
  }

  function isoDate(year, month, day) {
    if (year < 1900 || year > 9999 || month < 1 || month > 12 || day < 1 || day > 31) {
      throw new ConversionError('日期超出有效范围。');
    }
    const date = new Date(Date.UTC(year, month - 1, day));
    if (date.getUTCFullYear() !== year || date.getUTCMonth() !== month - 1 || date.getUTCDate() !== day) {
      throw new ConversionError('日期不存在。');
    }
    return String(year).padStart(4, '0') + '-' + String(month).padStart(2, '0') + '-' + String(day).padStart(2, '0');
  }

  function parseDate(value, date1904) {
    if (isBlank(value)) return { text: '', monthOnly: false };
    if (value instanceof Date) {
      if (!Number.isFinite(value.getTime())) throw new ConversionError('日期无法识别。');
      return { text: isoDate(value.getUTCFullYear(), value.getUTCMonth() + 1, value.getUTCDate()), monthOnly: false };
    }
    const text = typeof value === 'string' ? value.trim() : '';
    if (typeof value === 'number' || /^\d+(?:\.\d+)?$/.test(text)) {
      const serial = Number(typeof value === 'number' ? value : text);
      const days = Math.floor(serial);
      if (!Number.isFinite(serial) || days < (date1904 ? 0 : 1) || days > 2958465 || (!date1904 && days === 60)) {
        throw new ConversionError('Excel 日期序列号无效。');
      }
      const epoch = date1904 ? Date.UTC(1904, 0, 1) : Date.UTC(1899, 11, days < 60 ? 31 : 30);
      const date = new Date(epoch + days * DAY_MS);
      return { text: isoDate(date.getUTCFullYear(), date.getUTCMonth() + 1, date.getUTCDate()), monthOnly: false };
    }
    const match = /^(\d{4})\s*([-/.])\s*(\d{1,2})(?:\s*\2\s*(\d{1,2}))?$/.exec(text)
      || /^(\d{4})\s*(年)\s*(\d{1,2})\s*月(?:\s*(\d{1,2})\s*日?)?$/.exec(text);
    if (!match) throw new ConversionError('日期无法识别，请填写日期或“2026年11月”这样的月份。');
    const year = Number(match[1]);
    const month = Number(match[3]);
    const monthOnly = match[4] === undefined;
    const day = monthOnly ? new Date(Date.UTC(year, month, 0)).getUTCDate() : Number(match[4]);
    return { text: isoDate(year, month, day), monthOnly: monthOnly };
  }

  function cellValue(sheet, row, col) {
    const coordinate = XLSX.utils.encode_cell({ r: row, c: col });
    const cell = sheet[coordinate];
    if (!cell) return '';
    if (cell.f !== undefined || cell.F !== undefined) {
      throw new ConversionError(coordinate + ' 使用了公式，请在 WPS 中计算后复制并粘贴为值，再转换。');
    }
    if (cell.t === 'e') throw new ConversionError(coordinate + ' 是错误单元格，请先在 WPS 中修正。');
    return cell.v === undefined || cell.v === null ? '' : cell.v;
  }

  function cellText(sheet, row, col) {
    const value = cellValue(sheet, row, col);
    if (isBlank(value)) return '';
    const cell = sheet[XLSX.utils.encode_cell({ r: row, c: col })];
    if (typeof value === 'number') {
      if (!Number.isSafeInteger(value)) throw new ConversionError('编号或名称含有无法准确表示的数字，请在 WPS 中改为文本。');
      return XLSX.utils.format_cell(cell).trim();
    }
    if (typeof value !== 'string') throw new ConversionError('编号和名称应填写文本。');
    if (value.length > 32767) throw new ConversionError('单元格文字超过 Excel 长度限制。');
    return value.trim();
  }

  function validateHeaders(sheet) {
    const normalized = function (row, col) { return String(cellValue(sheet, row, col)).replace(/\s/g, ''); };
    const expected = ['序号', '设备编号', '设备名称'];
    expected.forEach(function (header, col) {
      if (normalized(0, col) !== header) throw new ConversionError('表头不匹配：第 1 行前 3 列应为“序号、设备编号、设备名称”。');
    });
    NODES.forEach(function (node, index) {
      const col = 3 + index * 2;
      const second = normalized(0, col + 1);
      if (normalized(0, col) !== node || (second !== '' && second !== node)
        || normalized(1, col) !== '计划完成时间' || normalized(1, col + 1) !== '实际完成时间') {
        throw new ConversionError('表头不匹配：“' + node + '”应包含“计划完成时间、实际完成时间”两列。请使用原始两行表头模板。');
      }
    });
  }

  function readWorkbook(buffer, filename) {
    if (!/\.xlsx$/i.test(filename || '')) throw new ConversionError('请选择 .xlsx 文件；请先在 WPS 中另存为 Excel 工作簿。');
    const bytes = buffer instanceof ArrayBuffer ? new Uint8Array(buffer)
      : ArrayBuffer.isView(buffer) ? new Uint8Array(buffer.buffer, buffer.byteOffset, buffer.byteLength) : null;
    if (!bytes || bytes.length === 0 || bytes.length > MAX_BYTES) throw new ConversionError('文件不能为空，且不能超过 20 MB。');
    if (bytes[0] !== 0x50 || bytes[1] !== 0x4b || bytes[2] !== 3 || bytes[3] !== 4) {
      throw new ConversionError('文件不是有效的 .xlsx 工作簿，或已加密；请在 WPS 中另存为未加密的 .xlsx。');
    }
    try {
      return XLSX.read(bytes, {
        type: 'array', sheets: SOURCE_SHEET, sheetRows: MAX_DEVICES + 3,
        cellFormula: true, cellDates: false, cellNF: true, cellText: false, bookVBA: false
      });
    } catch (error) {
      throw new ConversionError('无法读取文件；请在 WPS 中另存为未加密的 .xlsx 工作簿后重试。');
    }
  }

  function convertWorkbook(workbook) {
    const sheet = workbook && workbook.Sheets && workbook.Sheets[SOURCE_SHEET];
    if (!sheet) throw new ConversionError('未找到“' + SOURCE_SHEET + '”sheet，请检查工作表名称。');
    validateHeaders(sheet);
    const range = XLSX.utils.decode_range(sheet['!fullref'] || sheet['!ref'] || 'A1:Q2');
    if (range.e.r >= MAX_DEVICES + 2) throw new ConversionError('表格范围超过 10000 个设备行，请删除末尾多余行或分批转换。');
    if ((sheet['!merges'] || []).some(function (merge) { return merge.e.r >= 2 && merge.s.c < 17; })) {
      throw new ConversionError('第 3 行起的数据区域含有合并单元格，请取消合并并补齐每行设备编号。');
    }
    Object.keys(sheet).forEach(function (address) {
      if (!/^[A-Z]+\d+$/.test(address)) return;
      const cell = sheet[address];
      if (XLSX.utils.decode_cell(address).c >= 17 && (!isBlank(cell.v) || cell.f !== undefined)) {
        throw new ConversionError('发现模板 17 列之外的内容（' + address + '），请按原始模板整理后转换。');
      }
    });
    const date1904 = Boolean(workbook.Workbook && workbook.Workbook.WBProps && workbook.Workbook.WBProps.date1904);
    const rows = [];
    const warnings = [];
    const issues = [];
    const seen = new Map();
    const stats = { devices: 0, nodes: 0, skipped: 0, monthDates: 0 };
    for (let row = 2; row <= range.e.r; row += 1) {
      try {
        const values = Array.from({ length: 17 }, function (_, col) { return cellValue(sheet, row, col); });
        if (values.every(isBlank)) continue;
        const deviceNo = cellText(sheet, row, 1);
        const deviceName = cellText(sheet, row, 2);
        if (!deviceNo) throw new ConversionError('B' + (row + 1) + ' 缺少设备编号。');
        if (seen.has(deviceNo)) throw new ConversionError('设备编号“' + deviceNo + '”重复，与第 ' + seen.get(deviceNo) + ' 行相同。');
        seen.set(deviceNo, row + 1);
        stats.devices += 1;
        NODES.forEach(function (node, index) {
          const col = 3 + index * 2;
          try {
            const plan = parseDate(values[col], date1904);
            const actual = parseDate(values[col + 1], date1904);
            stats.monthDates += Number(plan.monthOnly) + Number(actual.monthOnly);
            if (!plan.text && !actual.text) { stats.skipped += 1; return; }
            rows.push([rows.length + 1, deviceNo, deviceName, node, plan.text, actual.text]);
            if (!plan.text && actual.text) {
              warnings.push({ row: row + 1, deviceNo: deviceNo, node: node,
                message: '第 ' + (row + 1) + ' 行，' + deviceNo + '，' + node + '：未填计划日期但有实际完成日期，已保留。' });
            }
          } catch (error) {
            issues.push({ row: row + 1, message: '第 ' + (row + 1) + ' 行，' + deviceNo + '，' + node + '（'
              + XLSX.utils.encode_cell({ r: row, c: col }) + '/' + XLSX.utils.encode_cell({ r: row, c: col + 1 }) + '）：' + error.message });
          }
        });
      } catch (error) {
        issues.push({ row: row + 1, message: '第 ' + (row + 1) + ' 行：' + error.message });
      }
    }
    if (issues.length) throw new ConversionError('发现 ' + issues.length + ' 处问题，请修正后重新选择文件。', issues);
    if (!rows.length) throw new ConversionError('没有可生成的节点记录，请在“项目节点计划”中填写设备编号和至少一个节点日期。');
    stats.nodes = rows.length;
    return { rows: rows, warnings: warnings, stats: stats };
  }

  function writeOutput(result) {
    const workbook = XLSX.utils.book_new();
    const sheet = XLSX.utils.aoa_to_sheet([HEADERS].concat(result.rows));
    sheet['!cols'] = [{ wch: 8 }, { wch: 29 }, { wch: 30 }, { wch: 26 }, { wch: 20 }, { wch: 20 }];
    sheet['!autofilter'] = { ref: sheet['!ref'] };
    XLSX.utils.book_append_sheet(workbook, sheet, TARGET_SHEET);
    return XLSX.write(workbook, { type: 'array', bookType: 'xlsx', compression: true });
  }

  return Object.freeze({ SOURCE_SHEET: SOURCE_SHEET, TARGET_SHEET: TARGET_SHEET, HEADERS: HEADERS,
    MAX_BYTES: MAX_BYTES, MAX_DEVICES: MAX_DEVICES, ConversionError: ConversionError,
    parseDate: parseDate, readWorkbook: readWorkbook, convertWorkbook: convertWorkbook, writeOutput: writeOutput });
});
