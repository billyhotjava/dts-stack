const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { chromium } = require('playwright-core');
const XLSX = require('./vendor/xlsx.full.min.js');

const htmlPath = process.argv[2];
const evidenceDir = process.argv[3];
if (!htmlPath || !evidenceDir) throw new Error('用法：node browser-smoke.cjs /path/to/工具.html /path/to/evidence');
fs.mkdirSync(evidenceDir, { recursive: true });

async function checkBrowser() {
  const browser = await chromium.launch({ executablePath: process.env.NODE_PLAN_CHROME || '/usr/bin/google-chrome',
    headless: true, args: ['--no-sandbox', '--disable-dev-shm-usage'] });
  try {
    const context = await browser.newContext({ offline: true, acceptDownloads: true,
      viewport: { width: 1366, height: 768 } });
    const externalRequests = [];
    const pageErrors = [];
    await context.route(/^https?:\/\//, async route => { externalRequests.push(route.request().url()); await route.abort(); });
    const page = await context.newPage();
    page.on('pageerror', error => pageErrors.push(error.message));
    page.on('console', message => { if (message.type() === 'error') pageErrors.push(message.text()); });
    await page.goto(pathToFileURL(path.resolve(htmlPath)).href);
    const input = page.locator('#workbook-file');
    const download = page.locator('#download');
    assert.equal(await download.isDisabled(), true);
    await input.setInputFiles(path.join(__dirname, '../test/原始信息表.xlsx'));
    await page.locator('#status.ready').waitFor({ state: 'visible' });
    assert.equal(await page.locator('#device-count').textContent(), '20');
    assert.equal(await page.locator('#record-count').textContent(), '83');
    assert.equal(await page.locator('#warning-count').textContent(), '1');
    assert.match(await page.locator('#warning-list').textContent(), /档案归档/);
    assert.equal(await page.locator('#preview-body tr').count(), 50);
    await page.screenshot({ path: path.join(evidenceDir, 'desktop.png'), fullPage: true });
    const received = page.waitForEvent('download');
    await download.click();
    const file = await received;
    assert.equal(file.suggestedFilename(), '原始信息表_节点计划导入.xlsx');
    const outputPath = path.join(evidenceDir, file.suggestedFilename());
    await file.saveAs(outputPath);
    const output = XLSX.read(fs.readFileSync(outputPath), { type: 'buffer' });
    assert.deepEqual(output.SheetNames, ['项目节点计划-导入']);
    const outputRows = XLSX.utils.sheet_to_json(output.Sheets[output.SheetNames[0]], { header: 1, defval: '' });
    assert.equal(outputRows.length, 84);
    const anomaly = outputRows.find(row => row[1] === 'EQP-02-01-001' && row[3] === '档案归档');
    assert.deepEqual(anomaly.slice(4), ['', '2026-09-30']);
    assert.equal(Object.values(output.Sheets[output.SheetNames[0]]).some(cell => cell && cell.f), false);

    await page.setViewportSize({ width: 375, height: 812 });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth), false);
    await page.screenshot({ path: path.join(evidenceDir, 'mobile.png'), fullPage: true });
    await input.setInputFiles({ name: '错误格式.xls', mimeType: 'application/vnd.ms-excel', buffer: fs.readFileSync(outputPath) });
    await page.locator('#status.error').waitFor({ state: 'visible' });
    assert.match(await page.locator('#status').textContent(), /请选择 .xlsx/);
    assert.equal(await download.isDisabled(), true);
    assert.equal(await page.locator('#result').isHidden(), true);

    const headers = ['序号', '设备编号', '设备名称', '发布公示', '', '完成招标', '', '合同签署', '', '设备到货', '', '设备测试投入使用', '', '设备验收', '', '档案归档', ''];
    const subheaders = ['', '', '', ...Array.from({ length: 7 }, () => ['计划完成时间', '实际完成时间']).flat()];
    const fixture = date => {
      const book = XLSX.utils.book_new();
      const sheet = XLSX.utils.aoa_to_sheet([headers, subheaders,
        [1, '=1+1', '<img src=x onerror="window.injected=true">', date]]);
      XLSX.utils.book_append_sheet(book, sheet, '项目节点计划');
      return Buffer.from(XLSX.write(book, { type: 'buffer', bookType: 'xlsx' }));
    };
    await input.setInputFiles({ name: '日期错误.xlsx', mimeType: 'application/octet-stream', buffer: fixture('2026-02-29') });
    await page.locator('#issues').waitFor({ state: 'visible' });
    assert.match(await page.locator('#issues').textContent(), /D3\/E3/);
    assert.equal(await download.isDisabled(), true);

    await input.setInputFiles({ name: '<img src=x>.xlsx', mimeType: 'application/octet-stream', buffer: fixture('2026年11月') });
    await page.locator('#status.ready').waitFor({ state: 'visible' });
    assert.equal(await page.locator('#record-count').textContent(), '1');
    assert.match(await page.locator('#normalization').textContent(), /1 个仅到月份/);
    assert.equal(await page.locator('#preview-body img').count(), 0);
    assert.match(await page.locator('#preview-body').textContent(), /<img src=x/);
    assert.equal(await page.evaluate(() => window.injected), undefined);
    assert.equal(await page.locator('#issues').isHidden(), true);
    await input.setInputFiles([]);
    assert.equal(await download.isDisabled(), true);
    assert.equal(await page.locator('#result').isHidden(), true);
    assert.deepEqual(externalRequests, []);
    assert.deepEqual(pageErrors, []);
    const report = { browser: browser.version(), fileProtocol: true, offline: true, externalRequests: 0,
      consoleAndPageErrors: 0, tasks: 20, records: 83, warnings: 1,
      checks: ['file selection', '83-row download', 'actual-only archive', 'pure values',
        'mobile layout', 'invalid extension resets results', 'invalid date blocks download',
        'HTML text is escaped', 'month-end date', 'clear selection resets results'] };
    fs.writeFileSync(path.join(evidenceDir, 'browser-report.json'), JSON.stringify(report, null, 2) + '\n');
    console.log(JSON.stringify(report, null, 2));
  } finally {
    await browser.close();
  }
}
checkBrowser().catch(error => { console.error(error); process.exitCode = 1; });
