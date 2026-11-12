import {createRequire} from 'node:module';
import {fileURLToPath,pathToFileURL} from 'node:url';
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url),{chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'playwright');
const base=process.env.DTS_REVIEW_BASE||pathToFileURL(path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../features/F1-协议差距界面补齐与评审/demo')).href;
const evidence=process.env.DTS_REVIEW_EVIDENCE||'/tmp/dts-integration-browser';fs.mkdirSync(evidence,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const context=await browser.newContext({viewport:{width:1366,height:900}}),page=await context.newPage();page.setDefaultTimeout(6000);
const errors=[],requests=[],checks=[];
page.on('pageerror',error=>errors.push(error.message));page.on('console',message=>{if(message.type()==='error')errors.push(message.text());});page.on('request',r=>{if(!r.url().startsWith('file:')&&!r.url().startsWith('data:'))requests.push(r.url());});
await context.route('**/*',r=>r.request().url().startsWith('file:')?r.continue():r.abort());
const go=async(view='overview')=>page.goto(base+'/'+(view==='connections'?'connections.html':'sources.html'+(view==='overview'?'':'?view='+view)),{waitUntil:'load'});
const check=async(name,run)=>{await run();checks.push({name,result:'PASS'});console.log('PASS',name);};
const click=async(action,id)=>page.locator('[data-i-action="'+action+'"]'+(id?'[data-id="'+id+'"]':'')).first().click();
const field=name=>page.locator('#i-plan-form [name="'+name+'"]');
const next=()=>page.locator('#i-plan-form button[type=submit]').click();
const newPlan=async kind=>{await go(kind);await click('create-plan');};
const firstStep=async kind=>{await newPlan(kind);await field('name').fill('评审'+kind+'任务');if(kind!=='file')await field('source').selectOption(kind==='database'?'pg':'api');await next();};
const close=()=>page.getByRole('dialog').getByRole('button',{name:'关闭抽屉',exact:true}).click();
const row=id=>page.locator('[data-i-row="'+id+'"]');
const menuViews=['overview','database','api','file','defaults','connections','connectors','drivers'];
try{
 await check('八个现有菜单完整保留，补充提案不作为侧栏菜单',async()=>{
  const titles=['接入概览','数据库接入','API 接入','离线文件接入','默认策略','连接管理','连接器目录','驱动管理'];
  for(const view of menuViews){await go(view);assert.deepEqual(await page.locator('.sidebar [data-integration-menu]').allTextContents(),titles);assert.equal(await page.locator('.sidebar a.active').count(),1);assert.ok((await page.locator('.sidebar a.active').getAttribute('data-host-route')).startsWith('/foundation/'));const source=await page.evaluate(()=>window.DTS_DEMO.pages[window.DTS_DEMO.page].source);assert.ok(source.endsWith({defaults:'AccessDefaultsPage.tsx',connections:'ConnectionProfilesPage.tsx',connectors:'ConnectorRegistryPage.tsx',drivers:'JdbcDriversPage.tsx'}[view]||'AccessWorkspace.tsx'),source);}
  await go();assert.equal(await page.locator('.sidebar [data-integration-menu]').filter({hasText:'填报'}).count(),0);assert.ok((await page.locator('.business-view').innerText()).includes('本轮补充内容（提案）'));
 });
 await check('任务列表字段、独立状态筛选、搜索提交和清空',async()=>{
  await go();assert.deepEqual(await page.locator('#integration-table th').allTextContents(),['接入名称','接入方式','来源 / 资源','同步模式','生命周期','健康状态','最近运行 ↓','负责人 / 密级','操作']);
  assert.equal(await page.locator('#integration-table tbody tr').count(),10);
  await page.locator('#i-lifecycle').selectOption('草稿');assert.equal(await page.locator('#integration-table tbody tr').count(),3);
  await page.locator('#i-health').selectOption('健康');assert.ok((await page.locator('#i-list').innerText()).includes('没有匹配'));
  await page.locator('#i-health').selectOption('');await page.locator('#i-lifecycle').selectOption('');await page.getByLabel('搜索接入任务',{exact:true}).fill('示例API');assert.equal(await page.locator('#integration-table tbody tr').count(),10);
  await page.locator('#i-search-form').getByRole('button',{name:'搜索',exact:true}).click();assert.equal(await page.locator('#integration-table tbody tr').count(),4);
  await page.getByLabel('搜索接入任务',{exact:true}).fill('');assert.equal(await page.locator('#integration-table tbody tr').count(),10);
 });
 await check('列表分页、每页条数及排序覆盖全部记录',async()=>{
  await go();await page.locator('[data-i-page="1"]').click();assert.equal(await page.locator('#i-list .page-current').innerText(),'2');assert.equal(await page.locator('#integration-table tbody tr').count(),2);
  await page.locator('#i-page-size').selectOption('20');assert.equal(await page.locator('#i-list .page-current').innerText(),'1');assert.equal(await page.locator('#integration-table tbody tr').count(),12);
  await page.locator('[data-i-sort=name]').click();const ascending=await page.locator('#integration-table tbody tr td:first-child').allTextContents();await page.locator('[data-i-sort=name]').click();assert.deepEqual(await page.locator('#integration-table tbody tr td:first-child').allTextContents(),ascending.slice().reverse());
 });
 await check('三类列表不混入其他来源，文件菜单进入列表',async()=>{
  for(const [view,kind]of[['database','数据库'],['api','API'],['file','离线文件']]){await go(view);assert.equal(await page.locator('#integration-table tbody tr').count(),4);assert.ok((await page.locator('h1').innerText()).includes(kind));assert.equal(await page.locator('#local-file').count(),0);if(view==='file')assert.ok(!(await page.locator('#integration-table tbody').innerText()).includes('增量同步'));}
 });
 await check('数据库三步向导、必填、发现与手动选表、返回保留输入',async()=>{
  await newPlan('database');await next();assert.equal(await field('name').evaluate(x=>x.validity.valueMissing),true);await field('name').fill('数据库完整评审');await field('source').selectOption('pg');await next();
  await field('selection').selectOption('manual');await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('请选择需要接入的源表'));
  await click('plan-discover');await page.getByLabel('选择 project_payment',{exact:true}).check();await next();assert.ok((await page.locator('#i-plan-form').innerText()).includes('确认接入计划'));
  await click('plan-prev');assert.equal(await page.getByLabel('选择 project_payment',{exact:true}).isChecked(),true);await next();await field('sync').selectOption('增量同步');await next();assert.equal(await field('incrementalColumn').evaluate(x=>x.validity.valueMissing),true);await field('incrementalColumn').fill('modified_at');await field('schedule').selectOption('Cron');await next();assert.equal(await field('cron').evaluate(x=>x.validity.valueMissing),true);await field('cron').fill('0 0 3 * * *');await next();
  assert.ok(page.url().includes('view=detail'));assert.equal(await page.locator('h1').innerText(),'数据库完整评审');assert.ok((await page.locator('[data-panel=i-overview]').innerText()).includes('尚无运行记录'));const savedId=new URL(page.url()).searchParams.get('id');await click('plan-edit',savedId);assert.equal(await field('name').inputValue(),'数据库完整评审');await next();assert.equal(await field('selection').inputValue(),'manual');assert.equal(await page.getByLabel('选择 project_payment',{exact:true}).isChecked(),true);await next();assert.equal(await field('cron').inputValue(),'0 0 3 * * *');
 });
 await check('API 相对路径与凭据参数校验，小样本修改后失效',async()=>{
  await firstStep('api');await field('path').fill('https://example.invalid/data');await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('站内相对路径'));
  await field('path').fill('/demo?token=not-a-secret');await click('plan-api-preview');assert.ok((await page.locator('#i-plan-error').innerText()).includes('凭据参数'));
  await field('path').fill('/demo/records');await click('plan-api-preview');assert.ok((await page.locator('#i-api-preview').innerText()).includes('不代表'));assert.ok((await page.locator('#i-api-preview').innerText()).includes('DEMO-001'));
  await field('recordPath').fill('data.items');assert.ok((await page.locator('#i-api-preview').innerText()).includes('已改变'));await next();await next();assert.ok(page.url().includes('view=detail'));
 });
 await check('任务详情四页签、执行等待反馈、删除确认及只读状态一致',async()=>{
  await go();await click('task-detail','DEMO_TASK_1');const tabs=page.getByRole('tablist',{name:'接入任务详情'});assert.deepEqual(await tabs.getByRole('tab').allTextContents(),['概览','运行历史','异常数据','变更记录']);
  await tabs.getByRole('tab',{name:'运行历史',exact:true}).click();assert.ok((await page.locator('[data-panel=i-history]').innerText()).includes('写入行数'));
  await click('plan-execute','DEMO_TASK_1');assert.ok((await page.locator('[data-panel=i-overview]').innerText()).includes('待执行（示例）'));assert.ok((await page.locator('[data-panel=i-overview]').innerText()).includes('未提供'));
  await click('plan-delete','DEMO_TASK_1');await page.locator('#i-confirm-delete-plan').click();assert.equal(await page.locator('[data-i-action=plan-edit]').isDisabled(),true);assert.equal(await page.locator('[data-i-action=plan-execute]').isDisabled(),true);
  await click('plan-back');await page.locator('#i-lifecycle').selectOption('已删除');assert.ok((await row('DEMO_TASK_1').innerText()).includes('已删除'));
 });
 await check('文件准入、换文件后重示例、原有横向字段配置',async()=>{
  await newPlan('file');await field('name').fill('文件评审任务');await field('file').setInputFiles({name:'test.csv',mimeType:'text/csv',buffer:Buffer.from('not parsed')});await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('解析示例'));await click('plan-file-preview');await field('file').setInputFiles({name:'other.xlsx',mimeType:'application/octet-stream',buffer:Buffer.from('not parsed')});await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('解析示例'));await click('plan-file-preview');await next();
  assert.deepEqual(await page.locator('.i-mapping thead th').allTextContents(),['','第 1 列','第 2 列']);assert.ok((await page.locator('.i-mapping').innerText()).includes('字段密级'));
  await page.getByLabel('第 2 列字段名称',{exact:true}).fill('business_code');await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('不能重复'));await page.getByLabel('第 2 列字段名称',{exact:true}).fill('amount');
 });
 await check('文件重建确认、模型归档约束和字段类型联动',async()=>{
  await field('structure').selectOption('reference_existing');await field('reference').selectOption('public.demo_template');await field('landing').selectOption('recreate_existing');await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('请确认全量重建'));await field('recreateConfirmed').check();
  await field('append').selectOption('model');await field('model').selectOption('archived');await next();assert.ok((await page.locator('#i-plan-error').innerText()).includes('模型已归档'));await field('model').selectOption('demo_order');assert.equal(await page.getByLabel('第 1 列字段类型',{exact:true}).isDisabled(),true);
  await next();await next();assert.ok(page.url().includes('view=detail'));assert.ok((await page.getByRole('tablist',{name:'接入任务详情'}).innerText()).includes('文件预检'));
 });
 await check('连接列表完整字段、分类过滤和系统默认数据湖保护',async()=>{
  await go('connections');assert.deepEqual(await page.locator('#integration-table th').allTextContents(),['名称','类型','连接器','地址 / JDBC','归属部门','状态','最近验证','操作']);await page.locator('#i-filter').selectOption('api');assert.equal(await page.locator('#integration-table tbody tr').count(),1);await page.locator('#i-filter').selectOption('');assert.equal(await row('lake').locator('[data-i-action=connection-edit]').isDisabled(),true);assert.equal(await row('lake').locator('[data-i-action=connection-delete]').isDisabled(),true);
  await click('connection-detail','lake');assert.equal(await page.locator('[data-i-action=connection-edit]').isDisabled(),true);assert.ok((await page.locator('.business-view').innerText()).includes('是否含密钥'));
 });
 await check('动态连接表单、API JSON 错误保留输入、凭据不回显',async()=>{
  await go('connections');await click('connection-new');let form=page.locator('#i-profile-form');await form.locator('[name=name]').fill('API表单评审');await form.locator('[name=connector]').selectOption('http');assert.equal(await form.locator('[name=type]').inputValue(),'API');assert.equal(await page.locator('.drawer-footer [data-i-action=connection-draft-test]').isHidden(),true);await form.locator('[name=endpoint]').fill('https://example.invalid');await form.locator('[name=auth]').selectOption('bearer');await form.locator('[name=authSecret]').fill('STATIC-SECRET-NOT-PERSISTED');await form.locator('[name=headers]').fill('{');await page.getByRole('dialog').getByRole('button',{name:'保存本地示例',exact:true}).click();assert.ok((await page.locator('#i-profile-error').innerText()).includes('JSON'));assert.equal(await form.locator('[name=name]').inputValue(),'API表单评审');
  await form.locator('[name=headers]').fill('{}');await page.getByRole('dialog').getByRole('button',{name:'保存本地示例',exact:true}).click();assert.equal(await form.count(),0);assert.ok(!(await page.locator('body').innerText()).includes('STATIC-SECRET-NOT-PERSISTED'));assert.ok(!(await page.evaluate(()=>JSON.stringify(window.DTS_INTEGRATION_DATA))).includes('STATIC-SECRET-NOT-PERSISTED'));
  const id=await page.locator('#integration-table tbody tr',{hasText:'API表单评审'}).getAttribute('data-i-row');await click('connection-edit',id);form=page.locator('#i-profile-form');assert.equal(await form.locator('[name=authSecret]').inputValue(),'');await close();
  await click('connection-new');form=page.locator('#i-profile-form');await form.locator('[name=name]').fill('Basic认证评审');await form.locator('[name=connector]').selectOption('http');await form.locator('[name=endpoint]').fill('https://example.invalid');await form.locator('[name=auth]').selectOption('basic');await form.locator('[name=authUser]').fill('demo-user');await form.locator('[name=authSecret]').fill('STATIC-BASIC-SECRET');await page.getByRole('dialog').getByRole('button',{name:'保存本地示例',exact:true}).click();const basicId=await page.locator('#integration-table tbody tr',{hasText:'Basic认证评审'}).getAttribute('data-i-row');await click('connection-edit',basicId);assert.equal(await form.locator('[name=authUser]').inputValue(),'demo-user');assert.equal(await form.locator('[name=authSecret]').inputValue(),'');await close();
 });
 await check('连接测试保留表单输入，测试反馈不伪造健康状态',async()=>{
  await go('connections');await click('connection-new');const form=page.locator('#i-profile-form');await form.locator('[name=name]').fill('测试输入保留');await page.getByRole('dialog').getByRole('button',{name:'测试连接',exact:true}).click();assert.equal(await form.locator('[name=name]').inputValue(),'测试输入保留');assert.ok((await page.locator('#i-profile-error').innerText()).includes('未执行真实测试'));await close();await click('connection-test','pg');assert.ok((await page.getByRole('dialog').innerText()).includes('未执行真实连接测试'));await close();assert.ok((await row('pg').innerText()).includes('未验证'));
 });
 await check('连接器分类、配置要求和缺驱动限制，创建连接带入选型',async()=>{
  await go('connectors');assert.equal(await row('sqlserver').locator('a[aria-disabled=true]').count(),1);await click('catalog-detail','postgresql');assert.ok((await page.getByRole('dialog').innerText()).includes('必填字段'));await page.getByRole('dialog').getByRole('link',{name:'创建数据源',exact:true}).click();await page.waitForLoadState('load');assert.equal(await page.locator('#i-profile-form [name=connector]').inputValue(),'postgresql');await close();await go('connectors');await page.locator('#i-filter').selectOption('API');assert.equal(await page.locator('#integration-table tbody tr').count(),1);
 });
 await check('驱动详情、元信息编辑和上传示例；未开放动作保持禁用',async()=>{
  await go('drivers');for(const name of ['校验','启用','禁用'])assert.equal(await row('driver-pg').getByRole('button',{name,exact:true}).isDisabled(),true);await click('driver-edit','driver-pg');await page.getByRole('dialog').getByLabel('版本号',{exact:true}).fill('review-version');await page.getByRole('dialog').getByRole('button',{name:'保存本地示例',exact:true}).click();assert.ok((await row('driver-pg').innerText()).includes('review-version'));await click('driver-upload');await page.getByRole('dialog').getByLabel('选择 JDBC 驱动 JAR',{exact:true}).setInputFiles({name:'example.jar',mimeType:'application/java-archive',buffer:Buffer.from('not uploaded')});await page.getByRole('dialog').getByRole('button',{name:'记录文件示例',exact:true}).click();assert.ok((await page.locator('#integration-table').innerText()).includes('仅选择文件（示例）'));
 });
 await check('默认配置四个原有区块只读，展示 API 认证定义和敏感值隐藏',async()=>{
  await go('defaults');assert.deepEqual(await page.locator('.business-view h2').allTextContents(),['当前默认策略','默认数据湖','连接器能力','API 接入约定']);assert.equal(await page.locator('.business-view input,.business-view textarea').count(),0);assert.ok((await page.locator('.business-view').innerText()).includes('[已隐藏]'));assert.ok((await page.locator('.business-view').innerText()).includes('认证方式'));
 });
 await check('只读与无权限状态禁止新增和修改，详情仍可查看',async()=>{
  await go('connections');await page.locator('#review-state').selectOption('disabled');assert.equal(await page.locator('[data-i-action=connection-new]').isDisabled(),true);await click('connection-detail','pg');assert.equal(await page.locator('[data-i-action=connection-edit]').isDisabled(),true);await page.locator('#review-state').selectOption('permission');assert.equal(await page.locator('.business-view').isHidden(),true);await page.locator('#review-state').selectOption('default');assert.equal(await page.locator('[data-i-action=connection-edit]').isDisabled(),false);
  await go();await page.locator('#review-state').selectOption('disabled');await page.locator('.i-create-menu summary').evaluate(el=>el.click());assert.equal(await page.locator('.i-create-menu').evaluate(el=>el.open),false);
  await page.goto(base+'/sources.html?view=database&state=disabled');assert.equal(await page.locator('[data-i-action=create-plan]').isDisabled(),true);
 });
 await check('八个页面在1366、768和390宽度加载，表格在区域内滚动',async()=>{
  for(const width of [1366,768,390]){await page.setViewportSize({width,height:900});for(const view of menuViews){await go(view);assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+2),view+' '+width);const ids=await page.locator('[id]').evaluateAll(els=>els.map(e=>e.id));assert.equal(ids.length,new Set(ids).size,view);if(width!==768)await page.screenshot({path:path.join(evidence,'integration-'+view+'-'+width+'.png'),fullPage:true,animations:'disabled'});}}
 });
 await page.setViewportSize({width:390,height:900});await go('connections');await click('connection-new');await page.locator('#i-profile-form [name=connector]').selectOption('http');assert.ok(await page.getByRole('dialog').evaluate(el=>el.scrollWidth<=el.clientWidth+2));await page.screenshot({path:path.join(evidence,'integration-api-connection-drawer-390.png'),fullPage:true,animations:'disabled'});await close();
 await newPlan('file');await field('name').fill('窄屏文件评审');await field('file').setInputFiles({name:'narrow.csv',mimeType:'text/csv',buffer:Buffer.from('fixed example')});await click('plan-file-preview');await next();assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+2));await page.screenshot({path:path.join(evidence,'integration-file-mapping-390.png'),fullPage:true,animations:'disabled'});
 await check('无控制台异常、失败资源和后台或外部网络请求',async()=>{assert.deepEqual(errors,[]);assert.deepEqual(requests,[]);});
}finally{
 fs.writeFileSync(path.join(evidence,'integration-verification.json'),JSON.stringify({browser:browser.version(),checks,console_errors:errors,external_requests:requests,chrome95_runtime:'NOT_RUN',product_backend_tests:'NOT_RUN',joint_design_review:'PENDING'},null,2));await browser.close();
}
