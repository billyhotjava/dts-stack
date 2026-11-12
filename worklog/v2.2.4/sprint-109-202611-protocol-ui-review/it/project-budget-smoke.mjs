import {createRequire} from 'node:module';
import {fileURLToPath,pathToFileURL} from 'node:url';
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'playwright');
const base=process.env.DTS_REVIEW_BASE||pathToFileURL(path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../features/F1-协议差距界面补齐与评审/demo')).href;
const out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/s109-project-budget-browser';
fs.mkdirSync(out,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const context=await browser.newContext({viewport:{width:1600,height:1000},acceptDownloads:true});
const page=await context.newPage(),errors=[],requests=[],checks=[];
page.on('pageerror',error=>errors.push(error.message));
page.on('console',message=>{if(message.type()==='error')errors.push(message.text());});
page.on('request',request=>{if(!/^(file|data|blob):/.test(request.url()))requests.push(request.url());});
await context.route('**/*',route=>route.request().url().startsWith('file:')?route.continue():route.abort());
const go=relative=>page.goto(base+'/'+relative,{waitUntil:'load'});
async function check(name,run){await run();assert.deepEqual(errors,[]);checks.push({name,result:'PASS'});console.log('PASS',name);}
try{
await check('三项目、当前批准预算和35笔实际付款可对账，币种和截止日一致',async()=>{
 await go('index.html');
 const data=await page.evaluate(()=>window.DTS_PROJECT_BUDGET);
 assert.equal(data.fictional,true);assert.equal(data.asOf,'2026-11-11');assert.equal(data.currency,'CNY');assert.equal(data.projects.length,3);assert.equal(data.payments.length,35);
 assert.equal(new Set(data.payments.map(row=>row.record_id)).size,35);
 assert.equal(data.budgets.reduce((sum,row)=>sum+row.approved_budget,0),13000000);
 assert.equal(data.contracts.reduce((sum,row)=>sum+row.contract_amount,0),9800000);
 assert.equal(data.payments.reduce((sum,row)=>sum+Math.round(Number(row.amount)*100),0),600000000);
 for(const project of data.projects){
  const rows=data.payments.filter(row=>row.project_code===project.code);
  assert.equal(rows.length,project.paymentCount);assert.equal(rows.reduce((sum,row)=>sum+Math.round(Number(row.amount)*100),0),project.paidAmount*100);
  const nodes=data.milestones.filter(row=>row.project_code===project.code);
  assert.equal(nodes.reduce((sum,row)=>sum+row.node_progress,0)/nodes.length,project.progress);
  for(const row of rows){assert.equal(row.contract_code,project.contractCode);assert.ok(row.record_date<=data.asOf);assert.equal(row.status,'PAID');}
 }
});
await check('预算执行率、合同支付进度与节点进度使用各自口径，项目筛选和恢复一致',async()=>{
 const summary=await page.locator('#project-budget-totals').innerText();assert.ok(summary.includes('46.15%'));assert.ok(summary.includes('61.22%'));
 await page.selectOption('#project-budget-filter','PRJ-2026-001');assert.equal(await page.locator('#project-budget-rows tr').count(),1);
 const row=await page.locator('#project-budget-rows').innerText();for(const value of ['40.00%','50.00%','75%'])assert.ok(row.includes(value));
 await page.selectOption('#project-budget-filter','');assert.equal(await page.locator('#project-budget-rows tr').count(),3);
});
await check('六份CSV可下载，付款金额与汇总一致，异常文件单独呈现',async()=>{
 await page.locator('#project-budget-review details summary').click();
 const links=page.locator('#project-budget-review a[download]');assert.equal(await links.count(),6);
 for(let index=0;index<6;index++){
  const pending=page.waitForEvent('download');await links.nth(index).click();const download=await pending;const content=fs.readFileSync(await download.path(),'utf8').replace(/^\uFEFF/,'');
  assert.ok(content.includes('project_code')||content.includes('code,'));
  if(download.suggestedFilename()==='project-payments.csv'){const lines=content.trim().split(/\r?\n/);assert.equal(lines.length,36);assert.equal(lines.slice(1).reduce((sum,line)=>sum+Math.round(Number(line.split(',')[4])*100),0),600000000);}
  if(download.suggestedFilename()==='project-payment-issues.csv')assert.ok(content.includes('无法识别'));
 }
});
await check('场景链路进入实际现有页面，保留资产、标准、质量和建模界面',async()=>{
 const links=await page.locator('#project-budget-review .page-links').first().locator('a').evaluateAll(nodes=>nodes.map(node=>node.getAttribute('href')));
 assert.equal(links.length,7);
 for(const href of links){await go(href);assert.ok(await page.locator('main').innerText());assert.ok(!await page.locator('body').innerText().then(text=>text.includes('页面不存在')));}
});
await check('BI项目和付款金额来自统一样例，金额图表可正常展示',async()=>{
 await go('governance-native.html?view=bi-analysis&analysisId=analysis-1');
 const actual=await page.evaluate(()=>{const B=window.DTS_BI;B.editing.spec.dimensions=[{field:'category_code',alias:null}];B.editing.spec.metrics=[{code:'total_value',alias:null}];B.queryState='success';return {rows:B.fixedRows(),chart:B.queryView(),dataset:B.data.datasets[0].name};});
 assert.deepEqual(actual.rows,[['PRJ-2026-001',2400000],['PRJ-2026-002',2200000],['PRJ-2026-003',1400000]]);assert.equal(actual.dataset,'项目资金执行数据集');assert.ok(actual.chart.includes('<svg'));assert.ok(actual.chart.includes('2400000'));
});
await check('项目看板覆盖相同三个项目，筛选项目三保留独立节点进度',async()=>{
 await go('governance-native.html?view=bi-project-cockpit&theme=tree');
 assert.equal(await page.locator('.bc-tree>li').count(),3);
 await page.locator('[data-g-action="bc-filter-toggle"]').click();await page.selectOption('#g-bc-query-majorProjectId','project-c');
 assert.equal(await page.locator('.bc-tree>li').count(),1);assert.ok((await page.locator('.bc-theme-body').innerText()).includes('45%'));
});
await check('评审入口与场景表格在宽屏和窄屏可用，表格局部滚动',async()=>{
 for(const width of [1600,390]){await page.setViewportSize({width,height:1000});await go('index.html');assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));await page.screenshot({path:path.join(out,'project-budget-'+width+'.png'),fullPage:true});}
 await page.setViewportSize({width:1600,height:1000});
});
await check('原有评审视图全部可打开，未发生脚本错误或后台请求',async()=>{
 await go('index.html');const hrefs=await page.locator('.review-page-card').evaluateAll(nodes=>Array.from(new Set(nodes.map(node=>node.getAttribute('href')).filter(href=>href&&href.includes('.html')))));
 assert.ok(hrefs.length>=158);
 for(const href of hrefs){await go(href);assert.ok(await page.locator('main').count(),href);assert.deepEqual(errors,[],href);}
 console.log('Views checked',hrefs.length);
});
assert.deepEqual(requests,[]);
fs.writeFileSync(path.join(out,'project-budget-verification.json'),JSON.stringify({result:'PASS',groups:checks.length,browser:browser.version(),checks,console_errors:errors,backend_requests:requests,scope:'static scenario only',cross_page_mutation:'NOT_IMPLEMENTED',production_tests:'NOT_RUN',build:'NOT_RUN',deployment:'NOT_RUN',customer_chrome95:'NOT_RUN'},null,2));
console.log(JSON.stringify({result:'PASS',groups:checks.length,browser:browser.version()}));
}finally{await browser.close();}
