const fs = require('node:fs');
const assert = require('node:assert/strict');
const { chromium } = require('/tmp/dts-audit-review-20261031/node_modules/playwright-core');
const out = '/tmp/dts-patent-ui-20261101';
const seed = JSON.parse(fs.readFileSync(`${out}/menu-seed.json`, 'utf8'));
let menuId = 1;
function menu(nodes, section = '', prefix = '') {
  return nodes.map(n => {
    const path = n.externalLink || `${prefix}/${n.path}`.replace(/\/{2,}/g, '/');
    return { id: menuId++, name: n.titleKey, displayName: n.title, path, icon: n.icon, deleted: false,
      metadata: JSON.stringify({ key: n.key, sectionKey: section || n.key, entryKey: n.key, titleKey: n.titleKey, title: n.title, icon: n.icon }),
      children: menu(n.children || [], section || n.key, path) };
  });
}
const menus = menu(seed.portalNavSections);
const uid = 'model.patent_reverse_model.dim_patent_lifecycle_status';
const spec = { id: 'patent-draft', planId: 'planning-public', revision: 1, checksum: 'model-checksum', name: '专利状态草稿', description: '专利生命周期状态编码', modelType: 'DIMENSION', layer: 'DWD', domainId: null, status: 'DRAFT', compatibilityMode: 'CANONICAL', implementationMode: 'DBT_BACKED', grain: { statement: '每个状态编码一行', keys: ['patent_status_code'] }, fields: [{ name: 'patent_status_code', displayName: '状态编码', dataType: 'text', nullable: false, role: 'KEY' }], sourceRefs: [], dependsOn: [], dimensionRefs: [] };
const definition = { id: 'shared-definition', name: '专利生命周期状态定义', systemCode: 'dim_patent', domainId: 'project-domain', revision: 2, status: 'CURRENT' };
const preview = { runId: 'patent-run', previewHash: 'hash', summary: { total: 1, ready: 1, create: 1, update: 0, skip: 0, conflict: 0, blocked: 0 }, items: [{ dbtUniqueId: uid, action: 'CREATE', conversionMode: 'DBT_BACKED', issues: [], proposedModelSpec: spec, proposedImplementation: { command: { projectKey: 'patent_reverse_model', dbtUniqueId: uid } } }] };
const result = { runId: 'patent-run', attemptId: 'attempt', status: 'FAILED', summary: { selected: 1, pending: 0, succeeded: 0, created: 0, updated: 0, skipped: 0, failed: 1, blocked: 0 }, items: [{ dbtUniqueId: uid, status: 'FAILED', modelSpecId: null, revision: null, issues: [{ code: 'MODEL_IMPORT_CANDIDATE_FAILED', message: '本次执行失败，未保存模型', severity: 'ERROR' }] }] };
(async () => {
  const browser = await chromium.connectOverCDP('http://127.0.0.1:9446');
  const context = await browser.newContext({ viewport: { width: 1366, height: 768 } });
  const page = await context.newPage();
  const evidence = { kind: 'remote-production-static-preview-with-mocked-API', browser: browser.version(), chrome95: 'NOT_RUN', liveApi: false, scenarios: [], requests: [], errors: [], failedRequests: [] };
  let mode = 'failed';
  page.on('pageerror', error => evidence.errors.push(error.message));
  page.on('requestfailed', request => evidence.failedRequests.push({ url: request.url(), failure: request.failure() }));
  page.on('console', message => { if (message.type() === 'error') evidence.errors.push(message.text()); });
  await page.addInitScript(() => {
    const now = String(Date.now());
    localStorage.setItem('dts.platform.userStore', JSON.stringify({ state: { userInfo: { id: 'draft-browser-reviewer', username: 'draft-browser-reviewer', fullName: '草稿回归验证', roles: ['ROLE_OP_ADMIN'], permissions: ['modeling.manage'], enabled: true }, userToken: { accessToken: 'isolated-browser-mock' } }, version: 0 }));
    localStorage.setItem('dts.platform.session.loginTs', now);
    localStorage.setItem('dts.platform.session.lastActivity', now);
  });
  await page.route(url => url.pathname.startsWith('/api/'), async route => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname;
    const method = request.method();
    evidence.requests.push({ method, path, query: url.search });
    const ok = data => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ status: 200, data, message: 'OK' }) });
    if (path === '/api/menu/tree') return ok(menus);
    if (path === '/api/session/status') return ok({ authenticated: true, remainingSeconds: 3600 });
    if (path === '/api/keycloak/auth/refresh') return ok({ authenticated: true, expiresIn: 3600, portalExpiresIn: 3600 });
    if (path === '/api/modeling/authorization') return ok({ canModel: true, canSelectDepartment: false, departmentCode: '1204', departments: [{ code: '1204', name: '规划部' }] });
    if (path === '/api/modeling/model-specs/creation-context') return ok({ planId: 'planning-public', departmentCode: '1204', writable: true });
    if (path === '/api/modeling/warehouse-plans/planning-public') return ok({ id: 'planning-public', code: 'wp_public', name: 'ods_progress_measure_v2', ownerDepartmentId: '1204', lifecycleStatus: 'DRAFT' });
    if (path === '/api/modeling/model-spec-imports/patent-run') return ok(mode === 'blocked' ? { ...preview, summary: { ...preview.summary, ready: 0, create: 0, blocked: 1 }, items: [{ ...preview.items[0], action: 'BLOCKED', conversionMode: 'BLOCKED', issues: [{ code: 'MODEL_IMPORT_NODE_ALREADY_OWNED', message: '模型属于其他部门公共层', severity: 'ERROR' }] }] } : preview);
    if (path === '/api/modeling/model-spec-imports/patent-run/apply') return mode === 'blocked' ? route.fulfill({ status: 404, contentType: 'application/json', body: JSON.stringify({ status: 404, message: 'No apply attempt' }) }) : ok(result);
    if (path === '/api/catalog/domains/tree') return ok([{ id: 'project-domain', code: 'PROJECT', name: '项目管理域' }]);
    if (path === '/api/modeling/model-specs') return ok([spec]);
    if (path === '/api/modeling/dimension-definitions') return ok([definition]);
    if (path === '/api/modeling/model-specs/workbench') return ok({ content: [{ kind: 'MODEL_SPEC', id: spec.id, name: spec.name, code: '', objectType: 'DIMENSION', planId: spec.planId, domainId: null, layer: 'DWD', status: 'DRAFT', revision: 1, editable: true, modelSpec: spec }, { kind: 'DIMENSION_DEFINITION', id: definition.id, name: definition.name, code: definition.systemCode, objectType: 'DIMENSION_DEFINITION', planId: null, domainId: definition.domainId, layer: null, status: 'CURRENT', revision: 2, editable: true, dimensionDefinition: definition }], totalElements: 2, page: 0, size: 10, totalPages: 1 });
    if (path === '/api/modeling/model-specs/access-capabilities') return ok({ [spec.id]: { canEdit: true, canManage: true } });
    if (path === '/api/modeling/model-specs/workbench-summaries') return ok([{ modelSpecId: spec.id, modelRevision: 1, modelChecksum: spec.checksum, readState: 'OK', publishedReadState: 'OK', build: null, published: null }]);
    if (path.includes('/sources')) return ok({ bindings: [], totalPages: 1 });
    if (path.endsWith('/implementation/capabilities')) return ok({ inputModesByModelType: {}, loadStrategies: [], materializationsByLoadStrategy: {} });
    if (method !== 'GET' && method !== 'HEAD' && path !== '/api/workbench/audit') throw new Error(`Unexpected write: ${method} ${path}`);
    return ok([]);
  });
  try {
    await page.goto('http://127.0.0.1:4197/#/data-modeling/dimensions/reverse?importRunId=patent-run');
    const content = page.getByRole('button', { name: '查看导入内容', exact: true });
    await content.waitFor({ timeout: 30000 });
    assert.equal(await page.getByRole('button', { name: '进入模型代码模式', exact: true }).count(), 0);
    await content.click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('状态编码', { exact: true }).scrollIntoViewIfNeeded();
    assert((await dialog.innerText()).includes('未绑定数据域'));
    assert((await dialog.innerText()).includes('尚未成功导入'));
    await page.screenshot({ path: `${out}/failed-content-desktop.png`, fullPage: true });
    evidence.scenarios.push({ name: 'failed import with no saved model retains inspectable fields and definition', result: 'PASS' });
    await page.setViewportSize({ width: 768, height: 900 });
    await page.screenshot({ path: `${out}/failed-content-narrow.png`, fullPage: true });
    const widths = await page.evaluate(() => ({ viewport: document.documentElement.clientWidth, document: document.documentElement.scrollWidth }));
    assert(widths.document <= widths.viewport + 1);
    evidence.scenarios.push({ name: 'narrow-screen content dialog', result: 'PASS', widths });
    mode = 'blocked';
    await page.setViewportSize({ width: 1366, height: 768 });
    await page.reload();
    await content.waitFor({ timeout: 30000 });
    await content.click();
    await dialog.getByText('状态编码', { exact: true }).scrollIntoViewIfNeeded();
    await page.screenshot({ path: `${out}/blocked-preview-content.png`, fullPage: true });
    evidence.scenarios.push({ name: 'blocked preview remains inspectable without an apply attempt', result: 'PASS' });
    mode = 'catalog';
    await page.goto('http://127.0.0.1:4197/#/data-modeling/dimensions/workbench');
    await page.getByText('维度定义（共享）', { exact: true }).waitFor({ timeout: 30000 });
    await page.getByText('专利状态草稿', { exact: true }).waitFor();
    const draftRow = page.getByRole('row').filter({ hasText: '专利状态草稿' });
    await draftRow.getByRole('button', { name: /编\s*辑/ }).waitFor();
    assert(await draftRow.getByRole('button', { name: /编\s*辑/ }).isEnabled());
    assert((await draftRow.innerText()).includes('未归属'));
    await page.screenshot({ path: `${out}/department-draft-catalog.png`, fullPage: true });
    evidence.scenarios.push({ name: 'department catalog distinguishes an unbound draft from reusable dimension definitions', result: 'PASS' });
    // Expected 404 from a blocked run without an apply attempt is captured separately.
    evidence.expectedErrors = evidence.errors.filter(e => e.includes('404'));
    evidence.errors = evidence.errors.filter(e => !e.includes('404'));
    assert.deepEqual(evidence.errors, []);
    assert.deepEqual(evidence.failedRequests, []);
    evidence.result = 'PASS';
  } catch (error) {
    evidence.result = 'FAIL'; evidence.failure = error.stack;
    await page.screenshot({ path: `${out}/failure.png`, fullPage: true });
    console.error(error.stack); process.exitCode = 1;
  } finally {
    fs.writeFileSync(`${out}/browser-evidence.json`, JSON.stringify(evidence, null, 2));
    console.log(JSON.stringify({ result: evidence.result, scenarios: evidence.scenarios, errors: evidence.errors, failedRequests: evidence.failedRequests }));
    await context.close(); await browser.close();
  }
})();
