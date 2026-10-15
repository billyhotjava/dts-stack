const assert = require('node:assert/strict');
const { test } = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const XLSX = require('./vendor/xlsx.full.min.js');
const converter = require('./converter.js');

const nodes = ['发布公示', '完成招标', '合同签署', '设备到货', '设备测试投入使用', '设备验收', '档案归档'];
function fixture(rows) {
  const first = ['序号', '设备编号', '设备名称'];
  const second = ['', '', ''];
  nodes.forEach(node => { first.push(node, ''); second.push('计划完成时间', '实际完成时间'); });
  const book = XLSX.utils.book_new();
  XLSX.utils.book_append_sheet(book, XLSX.utils.aoa_to_sheet([first, second].concat(rows)), '项目节点计划');
  return book;
}
function csvRows(name) {
  const lines = fs.readFileSync(path.join(__dirname, '../test', name + '.csv'), 'utf8').trimEnd().split(/\r?\n/);
  const fields = lines.shift().split(',');
  return lines.map(line => Object.fromEntries(line.split(',').map((value, i) => [fields[i], value])));
}

test('真实工作簿：20 个任务生成 83 行，逐项匹配 CSV 日期和设备信息', () => {
  const input = fs.readFileSync(path.join(__dirname, '../test/原始信息表.xlsx'));
  const result = converter.convertWorkbook(converter.readWorkbook(input, '原始信息表.xlsx'));
  assert.deepEqual(result.stats, { devices: 20, nodes: 83, skipped: 57, monthDates: 0 });
  assert.equal(result.warnings.length, 1);
  assert.equal(result.warnings[0].deviceNo, 'EQP-02-01-001');
  const names = new Map(csvRows('ods_eqp_project_info').map(row => [row.device_no, row.device_name]));
  const expected = csvRows('ods_eqp_node_plan_import').map(row => [row.device_no, names.get(row.device_no), row.node_name,
    converter.parseDate(row.plan_finish_date).text, converter.parseDate(row.actual_finish_date).text]);
  const sort = rows => rows.sort((a, b) => (a[0] + a[2]).localeCompare(b[0] + b[2]));
  assert.deepEqual(sort(result.rows.map(row => row.slice(1))), sort(expected));
  assert.deepEqual(result.rows.map(row => row[0]), Array.from({ length: 83 }, (_, i) => i + 1));
});

test('输出是只有目标 sheet 的纯值 Excel，可再次读取，且保留空日期', () => {
  const result = converter.convertWorkbook(fixture([['4.1.1', '001', '=设备名称', '', '2026/9/30']]));
  const book = XLSX.read(converter.writeOutput(result), { type: 'array', cellFormula: true });
  assert.deepEqual(book.SheetNames, ['项目节点计划-导入']);
  const sheet = book.Sheets[book.SheetNames[0]];
  const rows = XLSX.utils.sheet_to_json(sheet, { header: 1, defval: '' });
  assert.deepEqual(rows, [converter.HEADERS, [1, '001', '=设备名称', '发布公示', '', '2026-09-30']]);
  assert.equal(sheet.C2.t, 's');
  assert.equal(sheet.C2.f, undefined);
  assert.equal(sheet['!autofilter'].ref, 'A1:F2');
});

test('重复执行不会追加记录，也不会修改原始工作簿', () => {
  const input = fixture([['一', 'PARENT', '上级任务'], ['4', 'CHILD', '设备', '2026-03-31']]);
  const snapshot = JSON.stringify(input);
  const first = converter.convertWorkbook(input);
  assert.deepEqual(converter.convertWorkbook(input), first);
  assert.equal(JSON.stringify(input), snapshot);
  assert.equal(first.stats.devices, 2);
  assert.equal(first.rows.length, 1);
});

test('上级自身的节点和只有实际日期的异常均保留，双空节点跳过', () => {
  const row = ['4', 'PARENT', '时统设备'];
  row[13] = '2027-03-15';
  row[16] = '2026-09-30';
  const result = converter.convertWorkbook(fixture([row]));
  assert.deepEqual(result.rows, [[1, 'PARENT', '时统设备', '设备验收', '2027-03-15', ''],
    [2, 'PARENT', '时统设备', '档案归档', '', '2026-09-30']]);
  assert.equal(result.warnings.length, 1);
  assert.equal(result.stats.skipped, 5);
});

test('数字编号按单元格显示格式保留前导零，允许缺少设备名称', () => {
  const book = fixture([[1, 1, '', '2026-06-30']]);
  book.Sheets['项目节点计划'].B3.z = '00000';
  assert.equal(converter.convertWorkbook(book).rows[0][1], '00001');
  assert.equal(converter.convertWorkbook(book).rows[0][2], '');
});

test('月份日期按月末转换，兼容闰年、斜杠、中文、点号和 Excel 序列号', () => {
  for (const [value, expected] of [
    ['2026年11月', '2026-11-30'], ['2028-02', '2028-02-29'], ['2026/2', '2026-02-28'],
    ['2026年6月30日', '2026-06-30'], ['2026/9/27', '2026-09-27'], ['2026.9.27', '2026-09-27'],
    [' 2026-09-27 ', '2026-09-27'], [46418, '2027-01-31'], ['46295', '2026-09-30'],
    [46295.75, '2026-09-30'], [1, '1900-01-01'], [59, '1900-02-28'], [61, '1900-03-01'],
    [new Date('2026-09-27T23:59:00Z'), '2026-09-27']
  ]) assert.equal(converter.parseDate(value).text, expected, String(value));
  for (const value of ['', ' ', null, undefined]) assert.equal(converter.parseDate(value).text, '');
  const result = converter.convertWorkbook(fixture([[1, 'A', '设备', '2026年11月']]));
  assert.equal(result.stats.monthDates, 1);
});

test('1904 日期系统按工作簿声明解释，并支持 1904-01-01', () => {
  assert.equal(converter.parseDate(0, true).text, '1904-01-01');
  const book = fixture([[1, 'A', '设备', 0]]);
  book.Workbook = { WBProps: { date1904: true } };
  const bytes = XLSX.write(book, { type: 'array', bookType: 'xlsx' });
  const result = converter.convertWorkbook(converter.readWorkbook(bytes, 'test.xlsx'));
  assert.equal(result.rows[0][4], '1904-01-01');
});

test('非法日期、Excel 虚构闰日、零日期不会被误转为有效日期', () => {
  for (const value of ['2026-02-29', '2027-04-31', '2026-13', '2026-00', '2026-01-00', '11/12/2026',
    '2026/1-2', '待定', '-', true, 0, 60, -1, Infinity, 2958466, new Date(NaN)]) {
    assert.throws(() => converter.parseDate(value), converter.ConversionError, String(value));
  }
  assert.throws(() => converter.convertWorkbook(fixture([[1, 'A', '设备', '2026-02-29']])), error => {
    assert.match(error.issues[0].message, /第 3 行.*A.*发布公示.*D3\/E3/);
    return true;
  });
});

test('缺少或重复设备编号会阻止整份导出，保留定位信息', () => {
  for (const rows of [[[1, '', '设备', '2026-03-31']],
    [[1, 'A', '设备', '2026-03-31'], [2, ' A ', '另一设备', '2026-04-30']]]) {
    assert.throws(() => converter.convertWorkbook(fixture(rows)), error => error.issues.length === 1);
  }
  const book = fixture([[1, 9007199254740992, '设备', '2026-03-31']]);
  assert.throws(() => converter.convertWorkbook(book), /发现 1 处问题/);
});

test('公式即使含缓存也不能静默使用；错误单元格同样拦截', () => {
  for (const cell of [{ t: 'n', v: 46295, f: 'TODAY()' }, { t: 'n', v: 46295, F: 'D3:D3' }, { t: 'e', v: 7 }]) {
    const book = fixture([[1, 'A', '设备', '2026-09-30']]);
    book.Sheets['项目节点计划'].D3 = cell;
    assert.throws(() => converter.convertWorkbook(book), error => error.issues.length === 1);
  }
});

test('错误 sheet、错误表头、数据区合并和额外列内容不能被静默忽略', () => {
  assert.throws(() => converter.convertWorkbook({ Sheets: {} }), /未找到/);
  const cases = [
    book => { book.Sheets['项目节点计划'].A1.v = '错误表头'; },
    book => { book.Sheets['项目节点计划'].E2.v = '错误日期类型'; },
    book => { book.Sheets['项目节点计划']['!merges'] = [{ s: { r: 2, c: 1 }, e: { r: 3, c: 1 } }]; },
    book => { book.Sheets['项目节点计划'].R3 = { t: 's', v: '额外节点' }; },
    book => { book.Sheets['项目节点计划']['!fullref'] = 'A1:Q10003'; }
  ];
  cases.forEach(change => {
    const book = fixture([[1, 'A', '设备', '2026-09-30']]);
    change(book);
    assert.throws(() => converter.convertWorkbook(book), converter.ConversionError);
  });
  assert.throws(() => converter.convertWorkbook(fixture([])), /没有可生成/);
  assert.throws(() => converter.convertWorkbook(fixture([[1, 'A', '设备']])), /没有可生成/);
});

test('仅接受有 ZIP 签名的非空 .xlsx；畸形文件给出可操作提示', () => {
  assert.throws(() => converter.readWorkbook(Buffer.from('test'), 'test.xls'), /请选择 .xlsx/);
  assert.throws(() => converter.readWorkbook(new ArrayBuffer(0), 'test.xlsx'), /不能为空/);
  assert.throws(() => converter.readWorkbook({}, 'test.xlsx'), /不能为空/);
  assert.throws(() => converter.readWorkbook(new Uint8Array(converter.MAX_BYTES + 1), 'test.xlsx'), /20 MB/);
  assert.throws(() => converter.readWorkbook(Buffer.from('test'), 'test.xlsx'), /不是有效/);
  assert.throws(() => converter.readWorkbook(new Uint8Array([80, 75, 3, 4, 0]), 'test.xlsx'), /无法读取/);
  const bytes = XLSX.write(fixture([[1, 'A', '设备', '2026-09-30']]), { type: 'array', bookType: 'xlsx' });
  assert.equal(converter.convertWorkbook(converter.readWorkbook(bytes, 'TEST.XLSX')).rows.length, 1);
});
