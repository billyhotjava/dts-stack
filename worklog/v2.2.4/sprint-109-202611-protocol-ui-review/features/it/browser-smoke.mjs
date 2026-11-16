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
  await page.locator('.document-library').waitFor({state:'visible'});
 });
 await check('文件维护必填校验、待审批结果、关闭与焦点',async()=>{
  await page.locator('[data-doc-action="edit"][data-id="doc-project-standard"]').click();
  const dialog=page.getByRole('dialog');
  await dialog.getByRole('button',{name:'保存送审示例'}).click();
  assert.equal(await dialog.getByLabel('维护原因').evaluate(x=>x.validity.valueMissing),true);
  await dialog.getByLabel('维护原因').fill('界面评审示例：补充修订说明。');
  await dialog.getByLabel('选择文件',{exact:true}).setInputFiles({name:'制度样例.doc',mimeType:'application/msword',buffer:Buffer.from([0xd0,0xcf,0x11,0xe0,0xa1,0xb1,0x1a,0xe1])});
  await page.waitForFunction(()=>Boolean(window.DTS_STANDARD_DOCUMENTS.upload));
  await dialog.getByRole('button',{name:'保存送审示例'}).click();
  assert.equal(await page.getByRole('dialog').count(),0);
  assert.ok((await page.evaluate(()=>document.activeElement.textContent)).includes('维护申请'));
  assert.ok((await page.locator('.document-library tbody tr').first().innerText()).includes('待审批（原版本保持）'));
 });
 await check('填报设计、下发、金额小数填写与提交',async()=>{
  await go('fill-forms');const before=await page.locator('[data-fp-action="select-field"]').count();
  await page.getByRole('button',{name:'日期',exact:true}).click();
  assert.equal(await page.locator('[data-fp-action="select-field"]').count(),before+1);
  await page.getByLabel('字段名称',{exact:true}).fill('计划发生日期');
  await page.getByRole('button',{name:'更新字段',exact:true}).click();
  assert.ok((await page.locator('#form-fields').innerText()).includes('计划发生日期'));
  await page.getByRole('button',{name:'保存表单设计',exact:true}).click();
  await go('fill-tasks');await page.getByRole('button',{name:'新建并下发',exact:true}).click();
  await page.getByRole('dialog').getByLabel('任务名称').fill('界面评审资金计划任务');
  await page.locator('#fp-dispatch-form [name="department"]').first().check();
  await page.locator('button[form="fp-dispatch-form"]').click();
  assert.ok((await page.locator('#fp-error').innerText()).includes('已下发'));
  await go('fill-entry');await page.getByLabel('资金计划编号',{exact:true}).fill('FP-TEST');
  await page.getByLabel('项目编码',{exact:true}).selectOption('PRJ-2026-001');
  await page.getByLabel('计划金额（元）',{exact:true}).fill('1200.50');
  await page.getByRole('button',{name:'提交填报',exact:true}).click();
  assert.ok((await page.locator('#fp-error').innerText()).includes('已提交'));
 });
 await check('12类算子可添加，配置与预览可观察',async()=>{
  await go('model-editor');
  for(const op of ['输入','输出','查询','转换','去重','合并','拆分','过滤','连接','统计','排序','批量加载'])await page.locator('[data-add-operator="'+op+'"]').click();
  assert.equal(await page.locator('.flow-node').count(),15);
  await page.locator('.flow-node[data-node=转换]').last().click();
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
  assert.ok(await page.getByRole('button',{name:'送审文件',exact:true}).isDisabled());
  await page.locator('#review-state').selectOption('success');
  assert.ok((await page.locator('#page-feedback').innerText()).includes('示例操作已完成'));
 });
 await check('USBKey反馈、PIN不外发与清空',async()=>{
  await go('login');await page.getByLabel('PIN码').fill('123456');
  await page.getByRole('button',{name:'验证示例登录'}).click();
  assert.equal(await page.getByLabel('PIN码').inputValue(),'');
  assert.ok((await page.locator('#login-feedback').innerText()).includes('未提交PIN'));
 });

 await check('12类算子专用字段、配置保存与切换保留',async()=>{
  await go('model-editor');
  const fields={输入:['来源连接','读取字段'],输出:['目标模型','写入方式'],查询:['查询字段','查询条件'],转换:['来源字段','目标字段','处理表达式'],去重:['去重字段','保留规则'],合并:['输入模型列表','合并方式','字段对应'],拆分:['拆分条件','匹配输出','其余输出'],过滤:['过滤条件','不满足条件处理'],连接:['左输入模型','右输入模型','关联字段','连接方式'],统计:['分组字段','统计函数','统计字段'],排序:['排序字段','排序方向','空值位置'],批量加载:['目标模型','批次大小','写入方式']};
  for(const [name,labels] of Object.entries(fields)){
   await page.locator('[data-add-operator="'+name+'"]').click();
   for(const label of labels)assert.ok(await page.getByLabel(label,{exact:true}).isVisible(),name+' / '+label);
  }
  const join=page.locator('.flow-node[data-node="连接"]').last();
  await join.click();await page.getByLabel('关联字段',{exact:true}).fill('left.business_code = right.code');
  await page.getByLabel('连接方式',{exact:true}).selectOption('左连接');
  await page.getByRole('button',{name:'应用到节点',exact:true}).click();
  await page.locator('.flow-node[data-node="排序"]').last().click();await join.click();
  assert.equal(await page.getByLabel('关联字段',{exact:true}).inputValue(),'left.business_code = right.code');
  assert.equal(await page.getByLabel('连接方式',{exact:true}).inputValue(),'左连接');
  assert.ok((await page.locator('#operator-preview').innerText()).includes('left.business_code = right.code'));
 });
 await check('永久销毁与还原入口保持各自动作',async()=>{
  await go('lifecycle');await page.getByRole('button',{name:'永久销毁',exact:true}).click();
  assert.equal(await page.getByLabel('操作方式',{exact:true}).inputValue(),'申请永久销毁');
  await page.getByLabel('确认说明',{exact:true}).fill('核对销毁范围');
  await page.getByRole('checkbox',{name:'我已核对示例对象及影响范围'}).check();
  await page.getByRole('button',{name:'确认示例操作',exact:true}).click();await page.keyboard.press('Escape');
  assert.ok((await page.locator('table').last().innerText()).includes('待审批（示例）'));
  assert.ok(!(await page.locator('table').last().innerText()).includes('已还原（示例）'));
  await go('lifecycle');await page.getByRole('button',{name:'还原',exact:true}).click();
  assert.equal(await page.getByLabel('操作方式',{exact:true}).inputValue(),'一键还原');
  await page.getByLabel('确认说明',{exact:true}).fill('核对恢复范围');
  await page.getByRole('checkbox',{name:'我已核对示例对象及影响范围'}).check();
  await page.getByRole('button',{name:'确认示例操作',exact:true}).click();await page.keyboard.press('Escape');
  assert.ok((await page.locator('table').last().innerText()).includes('已还原（示例）'));
 });
 await check('制度文件选取、删除免选文件与三格式样例下载',async()=>{
  await go('standards');await page.locator('[data-doc-action="edit"][data-id="doc-intake-policy"]').click();
  await page.getByLabel('维护原因',{exact:true}).fill('核对静态选择流程');
  await page.getByRole('button',{name:'保存送审示例',exact:true}).click();
  assert.equal(await page.getByLabel('选择文件',{exact:true}).evaluate(x=>x.validity.valueMissing),true);
  await page.getByLabel('选择文件',{exact:true}).setInputFiles({name:'wrong.exe',mimeType:'application/octet-stream',buffer:Buffer.from('sample')});
  assert.ok((await page.locator('#doc-file-feedback').innerText()).includes('DOC'));
  await page.locator('#doc-maintenance').selectOption('删除');
  assert.ok(await page.getByLabel('选择文件',{exact:true}).isDisabled());
  await page.setViewportSize({width:390,height:844});
  assert.ok(await page.getByRole('dialog').evaluate(x=>x.getBoundingClientRect().width<=innerWidth));
  await page.screenshot({path:path.join(evidence,'document-drawer-390.png')});
  await page.setViewportSize({width:1366,height:768});
  await page.getByRole('button',{name:'保存送审示例',exact:true}).click();
  assert.ok((await page.locator('.document-library').innerText()).includes('待审批（原版本保持）'));
  for(const [id,version,ext,magic] of [['doc-project-standard',2,'doc','d0cf11e0a1b11ae1'],['doc-quality-policy',1,'docx','504b'],['doc-intake-policy',1,'pdf','25504446']]){
   const event=page.waitForEvent('download');await page.locator('[data-doc-action="download"][data-id="'+id+'"][data-version="'+version+'"]').click();
   const download=await event;assert.ok(download.suggestedFilename().endsWith('.'+ext));
   assert.ok(fs.readFileSync(await download.path()).toString('hex').startsWith(magic));
  }
 });
 await check('填报模板、导入预览、错误行与有效行草稿',async()=>{
  await go('fill-summary');
  const templateEvent=page.waitForEvent('download');await page.getByRole('button',{name:'下载填报模板',exact:true}).click();
  const template=await templateEvent;assert.ok(fs.readFileSync(await template.path(),'utf8').includes('plan_code'));
  await page.getByRole('button',{name:'导入填报数据',exact:true}).click();
  assert.ok(await page.getByRole('button',{name:'保存有效行草稿示例',exact:true}).isDisabled());
  const text=await page.evaluate(()=>{const P=DTS_FUNDING_PLAN,row=P.copy(P.state.records[0]),schema=P.schema(P.task('funding-202611').formVersion);row.data.plan_code='FP-BROWSER-IMPORT';row.data.planned_amount='1200.50';const bad=P.copy(row);bad.data.plan_code='';return P.csv([row,bad],schema);});
  await page.getByLabel('选择填报文件',{exact:true}).setInputFiles({name:'填报样例.csv',mimeType:'text/csv',buffer:Buffer.from(text)});
  await page.waitForFunction(()=>DTS_FUNDING_UI.import!==null);
  assert.ok((await page.locator('#fp-import-preview').innerText()).includes('编号必填'));
  await page.setViewportSize({width:390,height:844});
  assert.ok(await page.getByRole('dialog').evaluate(x=>x.getBoundingClientRect().width<=innerWidth));
  await page.screenshot({path:path.join(evidence,'fill-import-drawer-390.png')});
  await page.setViewportSize({width:1366,height:768});
  const errorEvent=page.waitForEvent('download');await page.getByRole('button',{name:'下载问题报告',exact:true}).click();
  assert.ok(fs.readFileSync(await (await errorEvent).path(),'utf8').includes('编号必填'));
  await page.getByLabel('选择填报文件',{exact:true}).setInputFiles({name:'另一个.csv',mimeType:'text/csv',buffer:Buffer.from('sample')});
  assert.ok(await page.getByRole('button',{name:'保存有效行草稿示例',exact:true}).isDisabled());
  await page.getByLabel('选择填报文件',{exact:true}).setInputFiles({name:'填报样例.csv',mimeType:'text/csv',buffer:Buffer.from(text)});
  await page.waitForFunction(()=>DTS_FUNDING_UI.import!==null);
  await page.getByRole('button',{name:'保存有效行草稿示例',exact:true}).click();
  assert.ok((await page.locator('#fp-error').innerText()).includes('草稿'));
  assert.equal(await page.evaluate(()=>DTS_FUNDING_PLAN.state.records.find(row=>row.data.plan_code==='FP-BROWSER-IMPORT').status),'已暂存');
 });
 await check('只读状态禁止行内维护和算子修改，查看与恢复正常可用',async()=>{
  await go('standards');
  const row=page.locator('.document-library tbody tr').first();const before=await row.innerText();
  await page.locator('#review-state').selectOption('disabled');
  assert.ok(await row.getByRole('button',{name:'维护申请',exact:true}).isDisabled());
  await row.getByRole('button',{name:'版本与比较',exact:true}).click();assert.ok((await page.getByRole('dialog').innerText()).includes('版本'));
  await page.keyboard.press('Escape');assert.equal(await row.innerText(),before);
  await page.locator('#review-state').selectOption('default');assert.ok(await row.getByRole('button',{name:'维护申请',exact:true}).isEnabled());
  await go('model-editor');await page.locator('#review-state').selectOption('disabled');
  for(const button of await page.locator('[data-add-operator]').all())assert.ok(await button.isDisabled());
  assert.ok(await page.getByLabel('处理表达式',{exact:true}).isDisabled());
  await page.locator('#review-state').selectOption('default');assert.ok(await page.getByLabel('处理表达式',{exact:true}).isEnabled());
  await page.goto(base+'/model-editor.html?state=disabled',{waitUntil:'load'});
  assert.ok(await page.getByLabel('处理表达式',{exact:true}).isDisabled());
  await page.locator('.flow-node[data-node=输入]').first().click();
  assert.ok(await page.getByLabel('来源连接',{exact:true}).isDisabled());
  await page.getByRole('button',{name:'预览示例结果',exact:true}).click();
  assert.ok((await page.getByRole('dialog').innerText()).includes('不提交加工任务'));
 });
 await check('侧栏按生产菜单分层，页内视图与提案有标识；加工配置预览与表单一致',async()=>{
  await go('model-editor');
  const sidebar=page.locator('.sidebar');
  assert.equal(await page.locator('.breadcrumbs').innerText(),'数据建模　›　维度建模　›　模型工作台　›　加工配置（图形化算子）');
  for(const sub of ['数据标准','维度建模','数据指标'])assert.ok(await sidebar.locator('.nav-sub',{hasText:sub}).isVisible(),sub);
  const active=sidebar.locator('a.active');
  assert.equal(await active.count(),1);assert.ok((await active.getAttribute('class')).includes('nav-child'));
  assert.equal(await active.getAttribute('data-host-route'),'/data-modeling/dimensions/workbench');assert.ok((await page.locator('[data-modeling-subview]').innerText()).includes('宿主页面'));
  assert.ok(!(await sidebar.innerText()).includes('图形化数据加工'));
  const preview=JSON.parse(await page.locator('#operator-preview code').innerText());
  assert.equal(preview.状态,'未应用，右侧为默认示例值');
  assert.equal(preview.配置.处理表达式,await page.getByLabel('处理表达式',{exact:true}).inputValue());
  await page.getByRole('button',{name:'应用到节点',exact:true}).click();
  assert.equal(JSON.parse(await page.locator('#operator-preview code').innerText()).状态,'已应用到节点');
  for(const [key,tag] of [['fill-forms','提案'],['reports','无菜单'],['masking','提案'],['screen-editor','页签']]){
   await go(key);if(key==='fill-forms'){assert.equal(await page.locator('.sidebar a.active').getAttribute('data-host-route'),'/foundation/data-sources');assert.ok((await page.locator('[data-integration-subview]').innerText()).includes('提案'));}else if(key==='reports')assert.ok((await page.locator('[data-portal-subview]').innerText()).includes('无菜单'));else if(key==='screen-editor'){assert.equal(await page.locator('.sidebar a.active').getAttribute('data-host-route'),'/bi/screens');assert.equal(await page.locator('.sidebar [data-screens-menu]').count(),1);assert.ok((await page.locator('[data-screens-subview]').innerText()).includes('补充提案'));}else if(['masking','backup'].includes(key))assert.ok((await page.locator('[data-security-subview]').innerText()).includes(tag),key);else assert.ok((await page.locator('.sidebar a.active').innerText()).includes(tag),key);
  }
 });


 await check('模型列表进入同一模型三步，加工配置在步骤切换后保留',async()=>{
  await go('modeling');
  await page.locator('[data-panel=models] tbody tr').first().getByRole('link',{name:'加工配置',exact:true}).click();
  assert.ok(page.url().includes('model-editor.html?step=implementation'));
  const steps=page.getByRole('tablist',{name:'建模步骤'});
  assert.deepEqual(await steps.getByRole('tab').allTextContents(),['模型设计','加工配置','构建']);
  await page.getByLabel('处理表达式',{exact:true}).fill('amount * 3');
  await page.getByRole('button',{name:'应用到节点',exact:true}).click();
  await steps.getByRole('tab',{name:'模型设计',exact:true}).click();
  assert.ok(await page.locator('[data-panel=wb-definition]').isVisible());
  assert.ok(await page.locator('#operator-canvas').isHidden());
  await steps.getByRole('tab',{name:'构建',exact:true}).click();
  assert.ok((await page.locator('[data-panel=wb-verification]').innerText()).includes('尚未执行构建'));
  await steps.getByRole('tab',{name:'加工配置',exact:true}).click();
  assert.equal(await page.getByLabel('处理表达式',{exact:true}).inputValue(),'amount * 3');
  assert.ok((await page.locator('#operator-preview').innerText()).includes('amount * 3'));
  await page.goto(base+'/model-editor.html?step=definition',{waitUntil:'load'});
  assert.ok(await page.locator('[data-panel=wb-definition]').isVisible());
  await page.goto(base+'/model-editor.html?step=verification',{waitUntil:'load'});
  assert.ok(await page.locator('[data-panel=wb-verification]').isVisible());
 });
 await check('37个业务视图的宿主菜单和提案标记与入口复核清单一致',async()=>{
  const audit=JSON.parse(fs.readFileSync(path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../features/F1-协议差距界面补齐与评审/assets/page-navigation-audit.json'),'utf8'));
  assert.equal(audit.pages.length,37);
  for(const item of audit.pages){
   await go(item.key);
   const active=page.locator('.sidebar a.active');
   assert.equal(await active.count(),1,item.key);
   assert.equal(await active.getAttribute('data-host-route'),item.host_menu_route,item.key);
   assert.equal(await active.getAttribute('data-menu-trail'),item.menu_path.join(' → '),item.key);
   if(['proposed_subview','admin_proposal'].includes(item.navigation_kind)){const proposal=await active.innerText()+(await page.locator('[data-integration-subview],[data-security-subview],[data-quality-subview],[data-services-subview],[data-portal-subview],[data-workbench-subview],[data-screens-subview]').count()?await page.locator('[data-integration-subview],[data-security-subview],[data-quality-subview],[data-services-subview],[data-portal-subview],[data-workbench-subview],[data-screens-subview]').innerText():'');assert.ok(proposal.includes('提案'),item.key);}
   if(item.navigation_kind==='existing_route_without_menu')assert.ok(((await active.innerText())+(item.key==='reports'?await page.locator('[data-portal-subview]').innerText():'')).includes('无菜单'),item.key);
  }
 });

 for(const key of ['index','file-import','fill-forms','model-editor','lifecycle','screen-editor','reports','standards','fill-summary']){
  await go(key);await page.screenshot({path:path.join(evidence,key+'-1366.png'),fullPage:key!=='index'});
 }
 await page.setViewportSize({width:390,height:844});
 for(const key of ['index','file-import','model-editor','lifecycle','screen-editor','reports','standards','fill-summary']){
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
