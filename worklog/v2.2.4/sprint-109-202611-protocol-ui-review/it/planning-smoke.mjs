import {createRequire} from 'node:module';
import {fileURLToPath,pathToFileURL} from 'node:url';
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url);
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'playwright');
const base=process.env.DTS_REVIEW_BASE||pathToFileURL(path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../features/F1-协议差距界面补齐与评审/demo')).href;
const evidence=process.env.DTS_REVIEW_EVIDENCE||'/tmp/dts-planning-browser';
fs.mkdirSync(evidence,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const context=await browser.newContext({viewport:{width:1366,height:900}});
const page=await context.newPage();page.setDefaultTimeout(6000);
const errors=[],requests=[],checks=[];
page.on('pageerror',e=>errors.push(e.message));
page.on('console',m=>{if(m.type()==='error')errors.push(m.text());});
page.on('request',r=>{if(!r.url().startsWith('file:')&&!r.url().startsWith('data:'))requests.push(r.url());});
await context.route('**/*',r=>r.request().url().startsWith('file:')?r.continue():r.abort());
const go=async view=>page.goto(base+'/planning.html?view='+view,{waitUntil:'load'});
const check=async(name,run)=>{await run();checks.push({name,result:'PASS'});console.log('PASS',name);};
const open=async(kind,code)=>page.locator('[data-planning-edit="'+kind+'"][data-code="'+code+'"]').click();
const form=()=>page.locator('#planning-form');
const row=code=>page.locator('[data-planning-record="'+code+'"]');
const save=()=>page.getByRole('dialog').locator('button[type=submit]').click();
const close=()=>page.getByRole('dialog').getByRole('button',{name:'关闭',exact:true}).click();
const confirm=async action=>{await page.getByRole('dialog').getByRole('button',{name:action,exact:true}).click();await page.getByRole('dialog').locator('#planning-confirm-action').click();};
const views=[['business-domains','业务分类与数据域'],['processes','业务过程'],['layers','数仓分层'],['marts','数据集市'],['subjects','主题域']];
try{
 await check('五个现有入口、默认入口和协议直达视图正确',async()=>{
  for(const [view,title] of views){
   await go(view);assert.equal(await page.locator('h1').innerText(),title);
   const nav=page.locator('.sidebar [data-planning-view]');assert.equal(await nav.count(),5);
   assert.deepEqual(await nav.allTextContents(),views.map(v=>v[1]));
   assert.equal(await page.locator('.sidebar a.active').getAttribute('data-host-route'),'/data-architecture?view='+view);
   assert.ok((await page.locator('.breadcrumbs').innerText()).includes(title));
  }
  await page.goto(base+'/planning.html');assert.equal(await page.locator('h1').innerText(),'业务分类与数据域');
  await page.goto(base+'/planning.html?pg=PG-121');assert.equal(await page.locator('h1').innerText(),'数仓分层');
  await page.goto(base+'/planning.html?pg=PG-001');assert.equal(await page.locator('h1').innerText(),'主题域');
 });
 await check('分类表、数据域表、范围筛选、搜索、排序与重置',async()=>{
  await go('business-domains');
  assert.deepEqual(await page.locator('#planning-scope th').allTextContents(),['分类名称','编码','数据域','操作']);
  assert.deepEqual(await page.locator('#planning-table th').allTextContents(),['编码','名称','上级分类','负责人','说明','操作']);
  await page.locator('[data-planning-category="示例支撑分类"]').click();assert.equal(await page.locator('#planning-table tbody tr').count(),1);
  assert.ok((await page.locator('#planning-table tbody').innerText()).includes('DEMO_RESOURCE'));
  await page.locator('[data-planning-reset]').click();assert.equal(await page.locator('#planning-table tbody tr').count(),3);
  await page.getByLabel('搜索名称、编码或说明',{exact:true}).fill('不存在');assert.ok((await page.locator('#planning-table').innerText()).includes('没有匹配'));
  await page.locator('[data-planning-reset]').click();
  await page.locator('[data-planning-sort=code]').click();assert.ok((await page.locator('#planning-table tbody tr').first().innerText()).startsWith('DEMO_CUSTOMER'));
  await page.locator('[data-planning-sort=code]').click();assert.ok((await page.locator('#planning-table tbody tr').first().innerText()).startsWith('DEMO_RESOURCE'));
 });
 await check('分类与数据域新建、必填、稳定编码、关联引用与删除约束',async()=>{
  await go('business-domains');await page.locator('[data-planning-new=categories]').click();await save();
  assert.equal(await form().locator('[name=code]').evaluate(x=>x.validity.valueMissing),true);
  await form().locator('[name=code]').fill('DEMO_TEST_CATEGORY');await form().locator('[name=name]').fill('评审测试分类');await save();
  await page.locator('[data-planning-category="评审测试分类"]').click();await page.locator('[data-planning-new="business-domains"]').click();
  assert.equal(await form().locator('[name=parent]').inputValue(),'评审测试分类');
  await form().locator('[name=code]').fill('DEMO_TEST_DOMAIN');await form().locator('[name=name]').fill('评审测试数据域');await save();
  assert.equal(await row('DEMO_TEST_DOMAIN').count(),1);
  await open('categories','DEMO_TEST_CATEGORY');assert.equal(await form().locator('[name=code]').isDisabled(),true);
  await page.getByRole('dialog').getByRole('button',{name:'删除',exact:true}).click();assert.ok((await page.getByRole('status').innerText()).includes('存在下级或关联对象'));
  await form().locator('[name=name]').fill('评审分类更名');await save();assert.ok((await row('DEMO_TEST_DOMAIN').innerText()).includes('评审分类更名'));
  await open('business-domains','DEMO_TEST_DOMAIN');await confirm('删除');assert.equal(await row('DEMO_TEST_DOMAIN').count(),0);
  await open('categories','DEMO_TEST_CATEGORY');await confirm('删除');assert.equal(await page.locator('#planning-scope').getByText('评审分类更名',{exact:true}).count(),0);
 });
 await check('业务过程归属数据域，编辑锁定编码和归属，停用保留历史',async()=>{
  await go('processes');assert.deepEqual(await page.locator('#planning-table th').allTextContents(),['过程编码','过程名称','数据域','状态','业务定义','操作']);
  await page.getByLabel('数据域',{exact:true}).selectOption({label:'示例订单域'});assert.equal(await page.locator('#planning-table tbody tr').count(),1);
  await open('processes','ORDER_ACCEPT');assert.equal(await form().locator('[name=code]').isDisabled(),true);assert.equal(await form().locator('[name=parent]').isDisabled(),true);await close();
  await row('ORDER_ACCEPT').getByRole('button',{name:'停用',exact:true}).click();await page.locator('#planning-confirm-action').click();assert.ok((await row('ORDER_ACCEPT').innerText()).includes('已停用'));
  await open('processes','ORDER_ACCEPT');assert.equal(await form().locator('input:enabled,select:enabled,textarea:enabled').count(),0);assert.equal(await page.getByRole('dialog').locator('button[type=submit]').count(),0);await close();
 });
 await check('内置分层只读，自定义分层派生类型、命名校验、删除和编码不复用',async()=>{
  await go('layers');assert.equal(await page.locator('#planning-table .planning-group').count(),3);
  assert.equal(await row('DWD').getByRole('button',{name:'删除',exact:true}).count(),0);await open('layers','DWD');assert.equal(await form().locator('input:enabled,select:enabled,textarea:enabled').count(),0);await close();
  await page.locator('[data-planning-new=layers]').click();await form().locator('[name=code]').fill('demo_review_layer');await form().locator('[name=name]').fill('评审测试分层');await form().locator('[name=system]').selectOption('DWD');
  assert.equal(await form().locator('[name=group]').inputValue(),'公共层');assert.equal(await form().locator('[name=model]').isDisabled(),true);
  await form().locator('[name=prefix]').fill('1_invalid');await save();assert.ok((await page.locator('#planning-form-error').innerText()).includes('命名前缀'));
  await form().locator('[name=prefix]').fill('review_');await save();assert.equal(await row('DEMO_REVIEW_LAYER').count(),1);
  await row('DEMO_REVIEW_LAYER').getByRole('button',{name:'删除',exact:true}).click();await page.locator('#planning-confirm-action').click();assert.equal(await row('DEMO_REVIEW_LAYER').count(),0);
  await page.locator('[data-planning-new=layers]').click();await form().locator('[name=code]').fill('DEMO_REVIEW_LAYER');await form().locator('[name=name]').fill('重复分层');await save();assert.ok((await page.locator('#planning-form-error').innerText()).includes('不能复用'));
  page.once('dialog',d=>d.accept());await close();
 });
 await check('数据集市完整表单、用途必填、草稿确认发布和退役',async()=>{
  await go('marts');await page.locator('[data-planning-new=marts]').click();await form().locator('[name=code]').fill('demo_review_mart');await form().locator('[name=name]').fill('评审测试集市');await form().locator('[name=parent]').selectOption({label:'示例业务分类'});await save();assert.equal(await form().locator('[name=description]').evaluate(x=>x.validity.valueMissing),true);
  await form().locator('[name=description]').fill('完整界面评审用途');await save();assert.ok((await row('DEMO_REVIEW_MART').innerText()).includes('草稿'));
  await open('marts','DEMO_REVIEW_MART');assert.equal(await page.getByRole('dialog').getByRole('button',{name:'退役',exact:true}).count(),0);await confirm('确认发布');assert.ok((await row('DEMO_REVIEW_MART').innerText()).includes('已确认'));
  await open('marts','DEMO_REVIEW_MART');await confirm('退役');assert.ok((await row('DEMO_REVIEW_MART').innerText()).includes('已退役'));
  await open('marts','DEMO_REVIEW_MART');assert.equal(await form().locator('input:enabled,select:enabled,textarea:enabled').count(),0);await close();
 });
 await check('集市内新建和维护分析主题，保留所属集市上下文',async()=>{
  await go('marts');await open('marts','DEMO_MART');assert.ok((await page.getByRole('dialog').innerText()).includes('示例订单分析'));
  await page.locator('[data-planning-subject-new=DEMO_MART]').click();assert.equal(await form().locator('[name=parent]').inputValue(),'示例业务集市');assert.equal(await form().locator('[name=parent]').isDisabled(),true);
  await form().locator('[name=code]').fill('demo_nested_subject');await form().locator('[name=name]').fill('评审集市内主题');await save();assert.ok((await page.locator('[aria-label="集市分析主题"]').innerText()).includes('评审集市内主题'));
  await page.locator('[data-planning-subject=DEMO_NESTED_SUBJECT]').click();assert.equal(await form().locator('[name=parent]').inputValue(),'示例业务集市');assert.equal(await form().locator('[name=code]').isDisabled(),true);
  await page.locator('[data-planning-return-mart=DEMO_MART]').click();await close();
 });
 await check('主题域归属集市，筛选、编码校验和退役只读',async()=>{
  await go('subjects');assert.deepEqual(await page.locator('#planning-table th').allTextContents(),['主题域编码','主题域名称','数据集市','用途说明','状态','操作']);
  await page.getByLabel('所属数据集市',{exact:true}).selectOption({label:'示例业务集市'});assert.equal(await page.locator('#planning-table tbody tr').count(),1);
  await page.locator('[data-planning-new=subjects]').click();await form().locator('[name=code]').fill('无效编码');await form().locator('[name=name]').fill('校验主题');await save();assert.equal(await form().locator('[name=code]').evaluate(x=>x.validity.patternMismatch),true);
  await form().locator('[name=code]').fill('demo_review_subject');await save();assert.equal(await row('DEMO_REVIEW_SUBJECT').count(),1);
  await page.locator('[data-planning-reset]').click();await open('subjects','DEMO_OLD_ANALYSIS');assert.equal(await page.getByRole('dialog').locator('button[type=submit]').count(),0);await close();
 });
 await check('未保存退出确认、只读和无权限状态不改变记录',async()=>{
  await go('business-domains');await open('business-domains','DEMO_ORDER');await form().locator('[name=name]').fill('不应保存');page.once('dialog',d=>d.dismiss());await close();assert.equal(await form().count(),1);page.once('dialog',d=>d.accept());await close();assert.ok((await row('DEMO_ORDER').innerText()).includes('示例订单域'));
  await page.locator('#review-state').selectOption('disabled');assert.equal(await page.locator('[data-planning-new=categories]').isDisabled(),true);
  await open('business-domains','DEMO_ORDER');assert.equal(await form().locator('input:enabled,select:enabled,textarea:enabled').count(),0);await close();
  await page.locator('#review-state').selectOption('permission');assert.equal(await page.locator('.business-view').isHidden(),true);assert.ok((await page.locator('.state-surface').innerText()).includes('暂无访问权限'));
  await page.locator('#review-state').selectOption('default');assert.equal(await row('DEMO_ORDER').count(),1);
 });
 await check('新增记录跨页显示，每页条数和筛选后的页码保持一致',async()=>{
  await go('subjects');
  for(let i=0;i<8;i++){
   await page.locator('[data-planning-new=subjects]').click();await form().locator('[name=code]').fill('DEMO_PAGE_'+i);await form().locator('[name=name]').fill('分页测试主题'+i);await form().locator('[name=parent]').selectOption({label:'示例业务集市'});await save();
  }
  assert.ok((await page.locator('#planning-pager').innerText()).includes('共 11 条'));assert.equal(await page.locator('#planning-table tbody tr').count(),10);
  await page.locator('[data-planning-page="1"]').click();assert.equal(await page.locator('#planning-pager .page-current').innerText(),'2');assert.equal(await page.locator('#planning-table tbody tr').count(),1);
  await page.getByLabel('搜索名称、编码或说明',{exact:true}).fill('DEMO_PAGE_0');assert.equal(await page.locator('#planning-pager .page-current').innerText(),'1');assert.equal(await page.locator('#planning-table tbody tr').count(),1);
  await page.locator('[data-planning-reset]').click();await page.locator('#planning-size').selectOption('20');assert.equal(await page.locator('#planning-table tbody tr').count(),11);
 });
 await check('390宽度表格操作可达，退役集市内的主题保持只读',async()=>{
  await page.setViewportSize({width:390,height:844});await go('marts');await open('marts','DEMO_RETIRED');await page.locator('[data-planning-subject=DEMO_OLD_ANALYSIS]').click();
  assert.equal(await form().locator('[name=parent]').inputValue(),'示例退役集市');assert.equal(await form().locator('input:enabled,select:enabled,textarea:enabled').count(),0);assert.equal(await page.getByRole('dialog').locator('button[type=submit]').count(),0);await close();
  await page.setViewportSize({width:1366,height:900});
 });
 await check('五个视图在1366、768和390宽度无页面横向溢出',async()=>{
  for(const width of [1366,768,390]){
   await page.setViewportSize({width,height:900});
   for(const [view] of views){await go(view);assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+2),view+' '+width);if(width!==768)await page.screenshot({path:path.join(evidence,'planning-'+view+'-'+width+'.png'),fullPage:true});}
  }
 });
 await check('浏览器无异常和后台请求',async()=>{assert.deepEqual(errors,[]);assert.deepEqual(requests,[]);});
}finally{
 fs.writeFileSync(path.join(evidence,'planning-verification.json'),JSON.stringify({browser:browser.version(),checks,console_errors:errors,external_requests:requests,chrome95_runtime:'NOT_RUN',product_backend_tests:'NOT_RUN',user_design_review:'PENDING'},null,2));await browser.close();
}
