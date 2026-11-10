import { createRequire } from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT || 'playwright');
const base=process.env.DTS_REVIEW_BASE || pathToFileURL(path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../features/F1-协议差距界面补齐与评审/demo')).href;
const evidence=process.env.DTS_REVIEW_EVIDENCE || '/tmp/dts-protocol-ui-browser';
fs.mkdirSync(evidence,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME || '/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const errors=[];const failedRequests=[];const externalRequests=[];const checks=[];const overflow=[];
const context=await browser.newContext({viewport:{width:1366,height:768},acceptDownloads:true});
await context.route('**/*',route=>{
 const url=new URL(route.request().url());
 if(url.origin!==new URL(base).origin){externalRequests.push(url.href);return route.abort();}
 return route.continue();
});
const page=await context.newPage();
page.setDefaultTimeout(6000);
page.on('pageerror',e=>errors.push({url:page.url(),message:e.message}));
page.on('console',m=>{if(m.type()==='error')errors.push({url:page.url(),message:m.text()});});
page.on('response',r=>{if(r.status()>=400)failedRequests.push({url:r.url(),status:r.status()});});
const go=async key=>{await page.goto(base+'/'+key+'.html',{waitUntil:'load'});};
const check=async(name,work)=>{await work();checks.push({name,result:'PASS'});console.log('PASS',name);};
try{
 await go('index');
 const metadata=await page.evaluate(()=>({pages:Object.keys(window.DTS_DEMO.pages),items:window.DTS_DEMO.items.length}));
 assert.equal(metadata.items,144);
 const allPages=['index','review',...metadata.pages];
 for(const width of [1366,768]){
  await page.setViewportSize({width,height:768});
  for(const key of allPages){
   await go(key);
   assert.ok(await page.locator('body').innerText(),key);
   const dimensions=await page.evaluate(()=>({document:document.documentElement.scrollWidth,view:innerWidth}));
   if(dimensions.document>dimensions.view+2)overflow.push({key,width,...dimensions});
  }
 }
 assert.deepEqual(overflow,[]);
 checks.push({name:'全部39页在1366和768宽度加载、无全页横向溢出',result:'PASS'});
 console.log('PASS all pages and viewports');
 await page.setViewportSize({width:1366,height:768});
 await check('144项可检索，单项链接进入对应界面',async()=>{
  await go('index');await page.locator('#task-search').fill('S10DC-248');
  assert.equal(await page.locator('#task-rows tr').count(),1);
  assert.ok((await page.locator('#task-rows').innerText()).includes('PG-002'));
  await page.locator('#task-rows .task-pages a').click();
  await page.waitForLoadState('load');
  assert.ok(page.url().includes('standards.html?pg=PG-002'));
  await page.locator('[data-panel=documents]').waitFor({state:'visible'});
 });
 await check('文件维护必填校验、待审批结果、关闭与焦点',async()=>{
  await page.locator('[data-panel=documents] tbody tr').first().getByRole('button',{name:'维护申请',exact:true}).click();
  const dialog=page.getByRole('dialog');
  await dialog.getByRole('button',{name:'确认示例操作'}).click();
  assert.equal(await dialog.locator('[name="申请原因"]').evaluate(x=>x.validity.valueMissing),true);
  await dialog.getByLabel('申请原因').fill('界面评审示例：补充修订说明。');
  await dialog.getByRole('button',{name:'确认示例操作'}).click();
  assert.ok((await page.getByRole('dialog').innerText()).includes('待审批'));
  await page.keyboard.press('Escape');assert.equal(await page.getByRole('dialog').count(),0);
  assert.ok((await page.evaluate(()=>document.activeElement.textContent)).includes('维护申请'));
  assert.ok((await page.locator('[data-panel=documents] tbody tr').first().innerText()).includes('待审批（示例）'));
 });
 await check('填报设计、下发、金额小数填写与提交',async()=>{
  await go('fill-forms');const before=await page.locator('#form-fields .field').count();
  await page.getByRole('button',{name:'日期',exact:true}).click();
  assert.equal(await page.locator('#form-fields .field').count(),before+1);
  await page.getByLabel('字段名称',{exact:true}).fill('业务发生日期');
  await page.getByRole('button',{name:'更新示例字段'}).click();
  assert.ok((await page.locator('#form-fields').innerText()).includes('业务发生日期'));
  await go('fill-tasks');await page.getByRole('button',{name:'新建并下发'}).click();
  await page.getByRole('dialog').getByLabel('任务名称').fill('界面评审填报任务');
  await page.getByRole('dialog').getByRole('button',{name:'确认示例操作'}).click();
  assert.ok((await page.getByRole('dialog').innerText()).includes('已下发'));
  await go('fill-entry');await page.getByLabel('业务编码',{exact:true}).fill('DEMO-TEST');
  await page.getByLabel('业务名称',{exact:true}).fill('界面评审业务');
  await page.getByLabel('业务金额',{exact:true}).fill('1200.50');
  await page.getByRole('button',{name:'提交填报',exact:true}).click();
  assert.ok((await page.locator('.state-feedback').first().innerText()).includes('已提交'));
 });
 await check('12类算子可添加，配置与预览可观察',async()=>{
  await go('model-editor');
  for(const op of ['输入','输出','查询','转换','去重','合并','拆分','过滤','连接','统计','排序','批量加载'])await page.locator('[data-add-operator="'+op+'"]').click();
  assert.equal(await page.locator('.flow-node').count(),15);
  await page.getByLabel('处理表达式').fill('amount * 2');
  await page.getByRole('button',{name:'应用到节点'}).click();
  assert.ok((await page.locator('.flow-node.selected').innerText()).includes('amount * 2'));
  await page.getByRole('button',{name:'预览示例结果',exact:true}).click();
  assert.ok((await page.getByRole('dialog').innerText()).includes('不提交加工任务'));
 });
 await check('审批结果显示与数据量单位区分',async()=>{
  await go('lifecycle');
  await page.locator('tbody tr').first().getByRole('button',{name:'审批',exact:true}).click();
  await page.getByRole('dialog').getByLabel('处理意见').fill('示例批准，仍不改变实际对象。');
  await page.getByRole('dialog').getByRole('button',{name:'确认示例操作'}).click();
  await page.keyboard.press('Escape');
  assert.ok((await page.locator('tbody tr').first().innerText()).includes('已批准（示例）'));
  assert.ok((await page.locator('.metrics').innerText()).includes('行'));
 });
 await check('API四类型与三格式响应示例',async()=>{
  await go('apis');await page.locator('#api-type').selectOption({label:'元数据查询'});
  await page.locator('#api-format').selectOption('XML');
  assert.ok((await page.locator('#api-response').innerText()).includes('<field>business_code</field>'));
  await page.locator('#api-format').selectOption('CSV');
  assert.ok((await page.locator('#api-response').innerText()).includes('field,type,title'));
 });
 await check('大屏逻辑配置、显隐、切换页面',async()=>{
  await go('screen-editor');await page.locator('[data-tab=interaction]').click();
  await page.getByLabel('动作',{exact:true}).selectOption({label:'显示或隐藏组件'});
  await page.getByRole('button',{name:'增加交互逻辑'}).click();
  assert.ok((await page.locator('#interaction-chain').innerText()).includes('显示或隐藏组件'));
  await page.getByRole('button',{name:'预览交互',exact:true}).click();
  assert.ok(await page.locator('#interactive-chart').isHidden());
  await page.getByRole('button',{name:'恢复组件显示'}).click();assert.ok(await page.locator('#interactive-chart').isVisible());
  await page.getByRole('button',{name:'明细页',exact:true}).click();
  assert.ok(await page.locator('#screen-detail').isVisible());
  await page.getByRole('button',{name:'总览页',exact:true}).click();assert.ok(await page.locator('#screen-detail').isHidden());
 });
 await check('Word、Excel、PDF本地样例可下载且格式有效',async()=>{
  await go('reports');
  for(const [label,extension,magic] of [['Word','docx','PK'],['Excel','xlsx','PK'],['PDF','pdf','%PDF']]){
   await page.locator('#report-format').selectOption(label);
   const downloadEvent=page.waitForEvent('download');await page.locator('#report-download').click();
   const download=await downloadEvent;assert.ok(download.suggestedFilename().endsWith('.'+extension));
   const file=await download.path();assert.ok(fs.readFileSync(file).subarray(0,4).toString().startsWith(magic));
  }
 });
 await check('加载、空、禁用、失败、权限与成功状态',async()=>{
  await go('sources');
  for(const mode of ['loading','empty','error','permission']){
   await page.locator('#review-state').selectOption(mode);assert.ok(await page.locator('.state-surface').isVisible());
  }
  await page.locator('#review-state').selectOption('error');
  await page.getByRole('button',{name:'重试示例'}).click();assert.ok(await page.locator('.business-view').isVisible());
  await go('standards');await page.locator('#review-state').selectOption('disabled');
  assert.ok(await page.getByRole('button',{name:'文件维护申请',exact:true}).isDisabled());
  await page.locator('#review-state').selectOption('success');
  assert.ok((await page.locator('#page-feedback').innerText()).includes('示例操作已完成'));
 });
 await check('USBKey反馈、PIN不外发与清空',async()=>{
  await go('login');await page.getByLabel('PIN码').fill('123456');
  await page.getByRole('button',{name:'验证示例登录'}).click();
  assert.equal(await page.getByLabel('PIN码').inputValue(),'');
  assert.ok((await page.locator('#login-feedback').innerText()).includes('未提交PIN'));
 });
 for(const key of ['index','file-import','fill-forms','model-editor','lifecycle','screen-editor','reports']){
  await go(key);await page.screenshot({path:path.join(evidence,key+'-1366.png'),fullPage:key!=='index'});
 }
 await page.setViewportSize({width:390,height:844});
 for(const key of ['index','file-import','model-editor','lifecycle','screen-editor','reports']){
  await go(key);const sizes=await page.evaluate(()=>({document:document.documentElement.scrollWidth,view:innerWidth}));
  assert.ok(sizes.document<=sizes.view+2,JSON.stringify({key,...sizes}));
  await page.screenshot({path:path.join(evidence,key+'-390.png'),fullPage:key!=='index'});
 }
 assert.deepEqual(errors,[]);assert.deepEqual(failedRequests,[]);assert.deepEqual(externalRequests,[]);
 checks.push({name:'控制台无异常、资源无404、无后台或外部网络请求',result:'PASS'});
 console.log('VERIFIED',checks.length,'checks; browser',browser.version());
} finally {
 const result={browser:browser.version(),source:process.env.DTS_REVIEW_SOURCE || 'remote-produced offline static files mirrored locally for browser inspection',base,checks,console_errors:errors,failed_requests:failedRequests,external_requests:externalRequests,overflow,
  chrome95_runtime:'NOT_RUN',product_backend_tests:'NOT_RUN',user_design_review:'PENDING'};
 fs.writeFileSync(path.join(evidence,'browser-verification.json'),JSON.stringify(result,null,2));
 await browser.close();
}
