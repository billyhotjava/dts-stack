// Sprint110 F3 walkthrough steps 1-5 and 7 on 84.99 as an institute data administrator.
// WALK_PHASE=create : steps 1-5 (tab, create app, grants, IP, issue token). The issued token is written to
//                     ./issued.token (mode 600) for the step-6 curl and blurred before any screenshot.
// WALK_PHASE=stats  : step 7 (call statistics) for the app created above.
// Password only from DTS_WALK_PASS; never printed.
const fs = require('fs');
const { chromium } = require('/opt/prod/s10/s10-stack/source/dts-platform-webapp/node_modules/@playwright/test');
const OUT = __dirname;
const BASE = 'https://bi.test.yuzhicloud.com';
const APP_CODE = process.env.WALK_APP_CODE || 'it110walk';
const IP = process.env.WALK_IP;
let n = Number(process.env.WALK_SHOT_START || 10);
const shot = async (page, name) => { await page.waitForTimeout(800); await page.screenshot({ path: `${OUT}/${n++}-${name}.png` }); console.log('shot', name); };

(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.HOME + '/.cache/ms-playwright/chromium-1248/chrome-linux64/chrome',
    args: ['--host-resolver-rules=MAP *.test.yuzhicloud.com 116.204.84.99', '--ignore-certificate-errors', '--no-proxy-server'],
  });
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1440, height: 900 }, locale: 'zh-CN' });
  const page = await context.newPage();
  page.on('response', r => {
    if (r.url().includes('/dataservice/') && r.request().method() !== 'GET') console.log('api', r.status(), r.request().method(), r.url().replace(BASE, ''));
    else if (r.status() >= 400) console.log('http', r.status(), r.request().method(), r.url().replace(BASE, '').slice(0, 100));
  });
  await page.goto(`${BASE}/#/auth/login`, { waitUntil: 'networkidle', timeout: 60000 });
  await page.waitForSelector('input[name=username]', { timeout: 30000 });
  await page.fill('input[name=username]', process.env.DTS_WALK_USER);
  await page.fill('input[name=password]', process.env.DTS_WALK_PASS);
  await page.click('button[type=submit]');
  await page.waitForTimeout(6000);

  // Step 1: 数据服务中心 → 访问令牌 → 外部应用
  await page.goto(`${BASE}/#/services/tokens`, { waitUntil: 'networkidle', timeout: 60000 });
  await page.waitForTimeout(3000);
  console.log('tabs', JSON.stringify(await page.$$eval('[role=tab]', els => els.map(e => e.innerText.trim()))));
  await page.getByRole('tab', { name: '外部应用' }).click();
  await page.waitForTimeout(3000);
  await shot(page, 'step1-external-apps');

  const openDetail = async () => {
    if (await page.locator('.ant-drawer-open').count()) { console.log('drawer already open'); return; }
    const row = page.locator('tr', { hasText: APP_CODE }).first();
    await row.getByRole('button', { name: /详\s*情/ }).click();
    await page.waitForSelector('.ant-drawer-open', { timeout: 15000 });
    await page.waitForTimeout(1500);
  };
  const drawerTab = async name => { await page.locator('.ant-drawer-open').getByRole('tab', { name }).click(); await page.waitForTimeout(1200); };

  if (process.env.WALK_PHASE === 'create' || process.env.WALK_PHASE === 'configure') {
   if (process.env.WALK_PHASE === 'create') {
    // Step 2: 新建外部应用（创建成功后页面自动打开详情抽屉）
    await page.getByRole('button', { name: '新建外部应用' }).first().click();
    const modal = page.locator('.ant-modal', { hasText: '新建外部应用' });
    await modal.getByLabel('应用编码').fill(APP_CODE);
    await modal.getByLabel('应用名称').fill('S110走查应用');
    await modal.getByLabel('所属单位').fill('信息中心（测试）');
    await modal.getByLabel('联系人').fill('xiezm');
    await shot(page, 'step2-create-form');
    await modal.locator('.ant-modal-footer .ant-btn-primary').click();
    await page.waitForTimeout(2500);
    await shot(page, 'step2-created');
   }

    // Step 3: 接口授权
    await openDetail();
    await shot(page, 'step3-drawer-basic');
    await drawerTab('接口授权');
    const boxes = page.locator('.ant-drawer-open .ant-checkbox-wrapper');
    for (let i = 0; i < await boxes.count(); i++) {
      const box = boxes.nth(i);
      if (!(await box.locator('input').isChecked())) await box.click();
    }
    await page.getByRole('button', { name: '保存授权' }).click();
    await page.waitForTimeout(1500);
    await shot(page, 'step3-grants');

    // Step 4: IP 白名单
    await drawerTab('IP 白名单');
    await page.locator('.ant-drawer-open textarea[placeholder*="10.1.2.3"]').fill(IP);
    await page.getByRole('button', { name: '保存白名单' }).click();
    await page.waitForTimeout(1500);
    await shot(page, 'step4-ip');

    // Step 5: 发放令牌，365 天
    await drawerTab('令牌');
    await page.locator('.ant-drawer-open .ant-select:visible').first().click();
    await page.locator('.ant-select-item-option', { hasText: '365 天' }).click();
    await page.getByRole('button', { name: '发放令牌' }).click();
    const tokenBox = page.locator('[data-testid=issued-token]');
    await tokenBox.waitFor({ timeout: 15000 });
    const token = (await tokenBox.innerText()).trim();
    fs.writeFileSync(`${OUT}/issued.token`, token, { mode: 0o600 });
    console.log('token captured, length', token.length);
    await tokenBox.evaluate(el => { el.style.filter = 'blur(6px)'; });
    await shot(page, 'step5-token-once-blurred');
    await page.getByRole('button', { name: '我已妥善保存' }).click();
    await page.waitForTimeout(1500);
    await shot(page, 'step5-token-list');
  } else if (process.env.WALK_PHASE === 'revoke') {
    // 收尾：作废走查令牌（走查结束后不保留有效令牌）
    await openDetail();
    await drawerTab('令牌');
    await page.locator('.ant-drawer-open tbody tr:visible').first().getByRole('button', { name: /作\s*废/ }).click();
    await page.locator('.ant-modal-confirm').getByRole('button', { name: /作\s*废/ }).click();
    await page.waitForTimeout(2000);
    console.log('token rows', JSON.stringify(await page.$$eval('.ant-drawer-open tbody tr:visible', trs => trs.map(tr => tr.innerText.replace(/\s+/g, ' ').trim()))));
    await shot(page, 'step8-token-revoked');
  } else {
    // Step 7: 调用统计
    await openDetail();
    await drawerTab('调用统计');
    await page.waitForTimeout(2000);
    const rows = await page.$$eval('.ant-drawer-open tbody tr', trs => trs.map(tr => tr.innerText.replace(/\s+/g, ' ').trim()));
    console.log('stats rows', JSON.stringify(rows));
    await shot(page, 'step7-stats');
    await page.keyboard.press('Escape');
    await page.waitForTimeout(1000);
    await shot(page, 'step7-list-today-calls');
  }
  await browser.close();
})().catch(e => { console.error(String(e).slice(0, 600)); process.exit(1); });
