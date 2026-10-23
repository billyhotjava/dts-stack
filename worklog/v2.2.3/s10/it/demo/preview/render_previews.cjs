// Screenshots each screen JSON through the real webapp build: the public screen page loads the JSON and every SQL
// data source is answered with the sample rows below, so colours, the hierarchical gantt and the charts are drawn by
// the shipped renderers. This is a colour preview, not a deployed-page acceptance and not real business data.
// With FIXTURES=<results.json from finance/verify/run_screen_sql.py> each query is answered with the rows that SQL
// returned from the fixture database instead.
//
// PLAYWRIGHT_CORE=<playwright-core dir> CHROME=<Chromium 95> DIST=<webapp dist> node render_previews.cjs <out> <json...>
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const { chromium } = require(process.env.PLAYWRIGHT_CORE);

const TODAY = '2026-10-21';
const NODES = ['发布公示', '完成招标', '合同签署', '设备到货', '设备测试投入使用', '设备验收', '档案归档'];
const STAGES = ['采购阶段', '采购阶段', '采购阶段', '交付阶段', '交付阶段', '验收归档', '验收归档'];

// [device_no, parent, seq_no, name, unit, person, deadline, plan finish of the 7 nodes, nodes done, late days of done nodes]
const DEVICES = [
  ['EQP-01', null, '一', 'XX测控系统设备', '测控总体部', '王建国', '2027-06-30'],
  ['EQP-01-01', 'EQP-01', '（一）', '测量分系统', '测控总体部', '李明', '2027-06-30'],
  ['EQP-01-01-001', 'EQP-01-01', '1', '高精度测量雷达', '测控总体部', '李明', '2027-05-31',
    ['2026-03-15', '2026-04-30', '2026-06-30', '2026-11-10', '2027-01-31', '2027-04-15', '2027-05-31'], 3, [0, 0, 12]],
  ['EQP-01-01-002', 'EQP-01-01', '2', '光电跟踪仪', '光电研究室', '赵磊', '2027-04-30',
    ['2026-03-31', '2026-05-20', '2026-07-15', '2026-12-20', '2027-02-28', '2027-03-31', '2027-04-30'], 3, [0, 0, 0]],
  ['EQP-01-01-003', 'EQP-01-01', '3', '数据处理服务器集群', '信息中心', '孙婷', '2027-03-31',
    ['2026-03-10', '2026-04-20', '2026-06-10', '2026-08-20', '2026-12-15', '2027-02-28', '2027-03-31'], 4, [0, 9, 0, 0]],
  ['EQP-01-01-004', 'EQP-01-01', '4', '时统设备', '测控总体部', '周强', '2027-03-31'],
  ['EQP-01-01-004-01', 'EQP-01-01-004', '4.1', 'GPS时统接收机', '测控总体部', '周强', '2027-02-28'],
  ['EQP-01-01-004-01-01', 'EQP-01-01-004-01', '4.1.1', 'GPS授时天线单元', '测控总体部', '周强', '2027-02-28',
    ['2026-04-15', '2026-06-15', '2026-08-31', '2026-12-31', '2027-01-31', '2027-02-15', '2027-02-28'], 2, [0, 0]],
  ['EQP-01-01-004-02', 'EQP-01-01-004', '4.2', '北斗时统接收机', '测控总体部', '周强', '2027-02-28',
    ['2026-04-10', '2026-06-05', '2026-07-25', '2026-11-30', '2027-01-15', '2027-02-15', '2027-02-28'], 3, [0, 0, 0]],
  ['EQP-01-02', 'EQP-01', '（二）', '通信分系统', '通信研究室', '陈刚', '2027-06-30'],
  ['EQP-01-02-001', 'EQP-01-02', '1', '光传输设备', '通信研究室', '陈刚', '2027-04-15',
    ['2026-03-25', '2026-05-10', '2026-06-30', '2026-09-30', '2026-12-31', '2027-03-15', '2027-04-15'], 3, [0, 0, 0]],
  ['EQP-01-02-002', 'EQP-01-02', '2', '卫星通信终端', '通信研究室', '吴迪', '2027-06-30',
    ['2026-05-10', '2026-06-30', '2026-08-31', '2026-12-10', '2027-03-31', '2027-05-31', '2027-06-30'], 3, [6, 0, 0]],
  ['EQP-02', null, '二', 'YY试验保障设备', '试验保障部', '刘洋', '2027-07-31'],
  ['EQP-02-001', 'EQP-02', '1', '环境模拟试验箱', '试验保障部', '刘洋', '2027-04-30',
    ['2026-04-30', '2026-06-20', '2026-08-15', '2026-10-31', '2027-01-15', '2027-03-31', '2027-04-30'], 3, [0, 0, 0]],
  ['EQP-02-002', 'EQP-02', '2', '振动试验台', '试验保障部', '刘洋', '2027-07-31',
    ['2026-07-31', '2026-10-10', '2026-12-31', '2027-03-31', '2027-05-31', '2027-06-30', '2027-07-31'], 1, [0]],
];

const day = (iso) => Date.parse(`${iso}T00:00:00Z`) / 86400000;
const iso = (d) => new Date(d * 86400000).toISOString().slice(0, 10);

function milestones(device) {
  const [, , , , , , , finishes, done, late] = device;
  return finishes.map((finish, i) => {
    const planStart = i === 0 ? iso(day(finish) - 30) : finishes[i - 1];
    if (i < done) {
      const actual = iso(day(finish) + late[i]);
      return { i, planStart, finish, actual, completed: true, late: late[i] > 0, overdue: false,
        delay: late[i], risk: '低', status: late[i] > 0 ? '逾期完成' : '按期完成' };
    }
    const until = day(finish) - day(TODAY);
    const status = until < 0 ? '逾期未完成' : until <= 30 ? '临期未完成' : '未到期';
    return { i, planStart, finish, actual: null, completed: false, late: false, overdue: until < 0,
      delay: until < 0 ? -until : 0, risk: until < 0 ? '高' : until <= 30 ? '中' : '低', status };
  });
}

const leaves = DEVICES.filter((d) => d[7]);
const progress = new Map(leaves.map((d) => [d[0], Math.round((1000 * d[8]) / 7) / 10]));
for (const d of [...DEVICES].reverse()) {
  if (progress.has(d[0])) continue;
  const kids = DEVICES.filter((k) => k[1] === d[0]).map((k) => progress.get(k[0]));
  progress.set(d[0], Math.round((10 * kids.reduce((a, b) => a + b, 0)) / kids.length) / 10);
}

function table(names, rows) {
  return { data: { cols: names.map((name) => ({ name })), rows } };
}

function ganttRows() {
  const names = ['device_no', 'parent_device_no', 'seq_no', 'device_name', 'display_order', 'resp_unit', 'resp_person',
    'capability_deadline', 'milestone_progress_rate', 'stage_label', 'milestone_label', 'plan_start_date',
    'plan_finish_date', 'actual_start_date', 'actual_finish_date', 'is_completed', 'is_overdue_completed',
    'is_overdue_open', 'delay_days', 'risk_level', 'status_label'];
  const rows = [];
  DEVICES.forEach((d, order) => {
    const head = [d[0], d[1], d[2], d[3], order + 1, d[4], d[5], d[6], progress.get(d[0])];
    if (!d[7]) { rows.push([...head, ...Array(12).fill(null)]); return; }
    for (const m of milestones(d)) {
      const prev = m.i > 0 ? milestones(d)[m.i - 1].actual : m.planStart;
      rows.push([...head, STAGES[m.i], NODES[m.i], m.planStart, m.finish, m.completed || m.overdue ? prev : null,
        m.actual, m.completed, m.late, m.overdue, m.delay, m.risk, m.status]);
    }
  });
  return table(names, rows);
}

function answer(query) {
  const all = leaves.flatMap((d) => milestones(d).map((m) => ({ d, m })));
  if (query.includes('root_task_name AS label')) return table(['label', 'value'], [['XX测控系统设备', 'EQP-01'], ['YY试验保障设备', 'EQP-02']]);
  if (query.includes('resp_unit AS label')) return table(['label', 'value'], [...new Set(leaves.map((d) => d[4]))].map((u) => [u, u]));
  if (query.includes('WITH RECURSIVE selected')) return ganttRows();
  if (query.includes('AS "逾期事项"')) {
    const rows = all.filter(({ m }) => m.overdue).sort((a, b) => b.m.delay - a.m.delay)
      .map(({ d, m }) => [d[3], NODES[m.i], m.finish, m.delay, d[4]]);
    return table(['设备', '逾期事项', '应完成', '逾期天数', '责任单位'], rows);
  }
  if (query.includes('AS "计划付款"')) {
    const plan = [120, 80, 260, 150, 310, 180, 240, 420, 160, 210, 300, 180, 140, 120, 90, 60];
    const paid = [120, 60, 230, 150, 280, 120, 190];
    const rows = plan.map((p, i) => [iso(day('2026-03-01') + 31 * i).slice(0, 7), p, i < paid.length ? paid[i] : null]);
    return table(['月份', '计划付款', '实际付款'], rows);
  }
  if (query.includes('AS "按期完成"')) {
    const rows = NODES.map((label, i) => {
      const at = all.filter(({ m }) => m.i === i).map(({ m }) => m);
      return [label, at.filter((m) => m.completed && !m.late).length, at.filter((m) => m.late).length,
        at.filter((m) => m.overdue).length, at.filter((m) => !m.completed && !m.overdue).length];
    });
    return table(['节点', '按期完成', '逾期完成', '逾期未完成', '待完成'], rows);
  }
  const done = all.filter(({ m }) => m.completed).length;
  const signed = leaves.filter((d) => d[8] >= 3).length;
  // The sign-rate query also filters on b.is_leaf, so it is matched before the device count.
  if (query.includes('contract_actual_date IS NOT NULL')) return table(['v'], [[Math.round((1000 * signed) / leaves.length) / 10]]);
  if (query.startsWith('SELECT count(*) AS v FROM public.biz_ads_eqp_tracking_board b WHERE b.is_leaf')) return table(['v'], [[leaves.length]]);
  if (query.includes('m.is_completed THEN 1')) return table(['v'], [[Math.round((1000 * done) / all.length) / 10]]);
  if (query.includes('FROM public.biz_dwd_eqp_milestone m')) return table(['v'], [[all.filter(({ m }) => m.overdue).length]]);
  if (query.includes('sum(b.paid_contrib)')) return table(['v'], [[40.4]]);
  if (query.includes('sum(b.contract_contrib)')) return table(['v'], [[2957.7]]);
  return null;
}

const fixtures = process.env.FIXTURES ? JSON.parse(fs.readFileSync(process.env.FIXTURES, 'utf8')) : null;

function fixtureAnswer(query) {
  const hit = fixtures[query];
  return hit && !hit.error ? table(hit.cols, hit.rows) : null;
}

function serve(dist) {
  const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml',
    '.png': 'image/png', '.woff2': 'font/woff2', '.json': 'application/json', '.ico': 'image/x-icon' };
  const server = http.createServer((req, res) => {
    const file = path.join(dist, decodeURIComponent(new URL(req.url, 'http://x').pathname));
    const target = file.startsWith(dist) && fs.existsSync(file) && fs.statSync(file).isFile() ? file : path.join(dist, 'index.html');
    res.writeHead(200, { 'content-type': types[path.extname(target)] || 'application/octet-stream' });
    fs.createReadStream(target).pipe(res);
  });
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server)));
}

(async () => {
  const [out, ...screens] = process.argv.slice(2);
  fs.mkdirSync(out, { recursive: true });
  const server = await serve(path.resolve(process.env.DIST));
  const base = `http://127.0.0.1:${server.address().port}`;
  const browser = await chromium.launch({ executablePath: process.env.CHROME, headless: true, args: ['--no-sandbox', '--disable-gpu'] });
  const report = { browser: browser.version(), today: TODAY, screens: [] };
  for (const file of screens) {
    const screen = JSON.parse(fs.readFileSync(file, 'utf8').replaceAll('"{{DATABASE_ID}}"', '1'));
    const page = await browser.newPage({ viewport: { width: 1920, height: 1080 } });
    const errors = [];
    const unanswered = [];
    page.on('pageerror', (error) => errors.push(error.message));
    page.on('console', (message) => { if (message.type() === 'error') errors.push(message.text()); });
    await page.route('**/api/**', async (route) => {
      const url = route.request().url();
      if (url.includes('/bi/api/public/screen/')) return route.fulfill({ json: { ...screen, public_uuid: 'demo' } });
      // No uploaded fonts or plugins: the screen falls back to the bundled defaults, as on a fresh installation.
      if (url.endsWith('/api/infra/screen-fonts')) return route.fulfill({ json: { data: [] } });
      if (url.endsWith('/bi/api/screen-plugins')) return route.fulfill({ json: [] });
      if (url.endsWith('/bi/api/dataset')) {
        const query = route.request().postDataJSON()?.native?.query || '';
        const body = fixtures ? fixtureAnswer(query) : answer(query);
        if (body) return route.fulfill({ json: body });
        unanswered.push(query.slice(0, 80));
      } else {
        unanswered.push(url.replace(base, ''));
      }
      return route.fulfill({ status: 404, json: { message: 'not mocked' } });
    });
    await page.goto(`${base}/?embed=1#/bi/public/screen/demo`);
    // locator.waitFor needs Element.checkVisibility, which Chromium 95 lacks.
    const ready = fixtures ? screen.components.find((c) => c.id.endsWith('-header-title')).config.text : '高精度测量雷达';
    await page.waitForFunction((text) => document.body.innerText.includes(text), ready, { timeout: 30000 });
    await page.waitForTimeout(2500);
    const name = path.basename(file, '.json');
    await page.screenshot({ path: path.join(out, `${name}.png`) });
    report.screens.push({ file: path.basename(file), theme: screen.theme, errors, unanswered });
    await page.close();
  }
  await browser.close();
  server.close();
  fs.writeFileSync(path.join(out, 'render-report.json'), JSON.stringify(report, null, 2) + '\n');
  console.log(JSON.stringify(report, null, 2));
})().catch((error) => { console.error(error); process.exit(1); });
