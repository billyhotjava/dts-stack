const fs = require('node:fs');
const assert = require('node:assert/strict');
const { chromium } = require('/tmp/dts-audit-review-20261031/node_modules/playwright-core');
const out = '/tmp/dts-patent-deploy-20261101';
(async () => {
  const browser = await chromium.connectOverCDP('http://127.0.0.1:9448');
  const context = browser.contexts()[0];
  const page = context.pages().find(p => p.url().includes('bi.test')) || await context.newPage();
  const evidence = { sourceCommit: 'e598f10b62c4b2b2cb7d7cffe28b4692cbdbe268', server: '116.204.84.99', origin: 'https://bi.test.yuzhicloud.com', browser: browser.version(), apiMocking: false, businessDataWrites: false, chrome95: 'NOT_RUN', scenarios: [], requests: [], errors: [], failedRequests: [] };
  page.on('pageerror', e => evidence.errors.push(e.message));
  page.on('console', m => { if (m.type() === 'error') evidence.errors.push(m.text()); });
  page.on('requestfailed', r => evidence.failedRequests.push({ path: new URL(r.url()).pathname, failure: r.failure() }));
  page.on('response', r => {
    const path = new URL(r.url()).pathname;
    if (path.startsWith('/api/') || path.includes('ReverseImportModelContent')) evidence.requests.push({ method: r.request().method(), path, status: r.status() });
  });
  try {
    await page.setViewportSize({ width: 1366, height: 768 });
    await page.reload({ waitUntil: 'domcontentloaded' });
    if (page.url().includes('/auth/login')) {
      await page.locator('input[name="username"]').waitFor({ timeout: 30000 });
      await page.locator('input[name="username"]').fill(process.env.DTS_QA_USERNAME);
      await page.locator('input[name="password"]').fill(process.env.DTS_QA_PASSWORD);
      await page.getByRole('button', { name: '登录', exact: true }).click();
      await page.waitForURL(u => !u.hash.includes('/auth/login'), { timeout: 30000 });
    }
    await page.goto('https://bi.test.yuzhicloud.com/#/workbench');
    await page.getByText('数据建模', { exact: true }).first().waitFor({ timeout: 30000 });
    evidence.scenarios.push({ name: 'real account login', result: 'PASS' });
    const workbenchLink = page.locator('a[href="#/data-modeling/dimensions/workbench"]');
    if (!page.url().includes('/data-modeling/dimensions/workbench') && !await workbenchLink.isVisible()) {
      if (!await page.getByText('维度建模', { exact: true }).first().isVisible()) await page.getByText('数据建模', { exact: true }).first().click();
      await page.getByText('维度建模', { exact: true }).first().click();
    }
    if (!page.url().includes('/data-modeling/dimensions/workbench')) await workbenchLink.click();
    await page.getByText('部门公共层：', { exact: true }).waitFor({ timeout: 30000 });
    const department = page.getByRole('combobox', { name: '建模所属部门', exact: true });
    if (await department.count()) {
      await department.click();
      await page.locator('.ant-select-item-option[title="规划部"]').click();
    }
    await page.getByRole('heading', { name: '维度建模', level: 1, exact: true }).waitFor({ timeout: 30000 });
    await page.getByText('维度定义（共享）', { exact: true }).first().waitFor({ timeout: 30000 });
    await page.getByText('dim_patent_lifecycle_status', { exact: true }).first().waitFor();
    await page.getByText('维度定义（共享）', { exact: true }).first().scrollIntoViewIfNeeded();
    await page.screenshot({ path: `${out}/live-planning-catalog.png`, fullPage: true });
    evidence.scenarios.push({ name: 'planning catalog shows patent model and shared dimension definitions distinctly', result: 'PASS' });
    const objectType = page.locator('select').filter({ has: page.locator('option[value="SOURCE"]') });
    const sourceResponse = page.waitForResponse(r => {
      const u = new URL(r.url());
      return u.pathname === '/api/modeling/model-specs/workbench' && u.searchParams.get('objectType') === 'SOURCE';
    });
    await objectType.selectOption('SOURCE');
    const source = await sourceResponse;
    assert.equal(source.status(), 200);
    await page.screenshot({ path: `${out}/live-source-filter.png`, fullPage: true });
    evidence.scenarios.push({ name: 'SOURCE filter uses the real catalog API without the previous 400 error', result: 'PASS', httpStatus: source.status() });
    await page.goto('https://bi.test.yuzhicloud.com/#/data-modeling/dimensions/reverse?importRunId=79564d20-c0ea-45dd-acbe-ec88995b6202');
    const contents = page.getByRole('button', { name: '查看导入内容', exact: true });
    await contents.first().waitFor({ timeout: 30000 });
    let opened = false;
    for (const button of await contents.all()) if (await button.isEnabled()) { await button.click(); opened = true; break; }
    assert(opened, 'historical retained preview must have model content');
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('heading', { name: /模型字段/ }).scrollIntoViewIfNeeded();
    assert((await dialog.innerText()).includes('本次预览的模型定义'));
    await page.screenshot({ path: `${out}/live-retained-import-content.png`, fullPage: true });
    evidence.scenarios.push({ name: 'real historical patent import retains inspectable definition and fields', result: 'PASS' });
    assert(evidence.requests.some(r => r.path.includes('ReverseImportModelContent-DKy7chiu') && r.status === 200), 'new component must be fetched from the deployed image');
    assert(!evidence.requests.some(r => r.method !== 'GET' && /model-spec-imports/.test(r.path)), 'smoke must not create or apply imports');
    const httpErrors = evidence.requests.filter(r => r.status >= 400);
    assert(httpErrors.every(r => r.method === 'GET' && r.status === 404 && r.path === '/api/modeling/model-spec-imports/79564d20-c0ea-45dd-acbe-ec88995b6202/apply'));
    evidence.expectedMissingApplyResult = httpErrors;
    evidence.expectedConsoleErrors = evidence.errors.filter(e => /Failed to load resource:.*404/.test(e));
    assert(evidence.expectedConsoleErrors.length <= httpErrors.length);
    evidence.errors = evidence.errors.filter(e => !/Failed to load resource:.*404/.test(e));
    assert.deepEqual(evidence.errors, []);
    // Navigation can cancel a stale read; retain its details rather than hiding it.
    assert(evidence.failedRequests.every(r => r.failure?.errorText === 'net::ERR_ABORTED'));
    evidence.result = 'PASS';
  } catch (e) {
    evidence.result = 'FAIL'; evidence.failure = e.stack;
    await page.screenshot({ path: `${out}/live-failure.png`, fullPage: true });
    console.error(e.stack); process.exitCode = 1;
  } finally {
    fs.writeFileSync(`${out}/live-browser-evidence.json`, JSON.stringify(evidence, null, 2));
    console.log(JSON.stringify({ result: evidence.result, scenarios: evidence.scenarios, errors: evidence.errors, failedRequests: evidence.failedRequests }));
    await browser.close();
  }
})();
