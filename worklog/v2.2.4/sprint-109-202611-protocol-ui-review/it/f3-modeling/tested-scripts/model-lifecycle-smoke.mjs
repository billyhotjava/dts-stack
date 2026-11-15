import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
const {chromium}=createRequire(import.meta.url)(process.env.DTS_REVIEW_PLAYWRIGHT||'playwright');
const base=process.env.DTS_REVIEW_BASE||'http://127.0.0.1:8767/demo';
const out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/f3-modeling';fs.mkdirSync(out,{recursive:true});fs.rmSync(path.join(out,'result.json'),{force:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const context=await browser.newContext({viewport:{width:1366,height:768}}),page=await context.newPage(),checks=[],errors=[],requests=[];
page.setDefaultTimeout(7000);page.on('dialog',d=>d.accept());page.on('pageerror',e=>errors.push(e.message));page.on('console',m=>{if(m.type()==='error')errors.push(m.text());});page.on('request',r=>{if(['fetch','xhr','websocket'].includes(r.resourceType()))requests.push(r.url());});
const check=async(name,run)=>{await run();assert.deepEqual(errors,[]);checks.push({name,result:'PASS'});console.log('PASS',name);};
const click=(action,id)=>page.locator('[data-m-action="'+action+'"]'+(id?'[data-id="'+id+'"]':'')).first().click();
const close=async()=>{const el=page.locator('[data-close-drawer]');if(await el.count())await el.first().click();};
const go=async(id='model-published')=>{await page.goto(base+'/modeling-native.html?view=dimensions-workbench&modelSpecId='+id);await page.waitForFunction(()=>window.DTS_MODEL_DELIVERY&&DTS_MODEL_DELIVERY.state.lifecycleInitialized);await page.locator('.m-stage').waitFor();};
const state=()=>page.evaluate(()=>{const L=DTS_MODEL_DELIVERY,id='model-published';return {revision:L.model(id).revision,published:L.state.published[id].modelRevision,deployment:L.deployment(id,'dev'),job:L.job(id,'dev'),runs:L.state.executions[id]||[],history:(L.state.revisions[id]||[]).map(x=>x.revision)};});
const facts=async(input,quality='FAILED',catalog='FAILED')=>{await click('ml-facts');await page.locator('#ml-input').selectOption(input);await page.locator('#ml-quality').selectOption(quality);await page.locator('#ml-catalog').selectOption(catalog);await click('ml-facts-save');await close();};
const plan=async(kind,extra={})=>{await click('ml-runs');await page.locator('#ml-kind').selectOption(kind);for(const [key,value]of Object.entries(extra)){if(key==='initialize')await page.locator('#ml-initialize').check();else await page.locator('#ml-'+key).fill(value);}await click('ml-run-create');};
const changeDescription=async(text)=>{await page.locator('#m-description').fill(text);await click('model-save');};
let initialRunCount=0,successId;
try {
 await check('十九个建模菜单与原字段、关系和加工入口保留',async()=>{
  await go();const views=await page.evaluate(()=>DTS_MODELING_VIEWS);assert.equal(views.length,19);
  for(const view of views){await page.goto(base+'/modeling-native.html?view='+view.key);await page.waitForFunction(()=>DTS_MODEL_DELIVERY.state.lifecycleInitialized);assert.equal(await page.locator('.sidebar [data-modeling-menu]').count(),19);assert.equal(await page.locator('.sidebar a.active').getAttribute('data-host-route'),view.route);assert.ok(await page.locator('h1').isVisible());}
  await go();for(const action of ['model-save','model-relations','model-data-management','model-step'])assert.ok(await page.locator('[data-m-action="'+action+'"]').count());assert.equal(await page.locator('[data-m-field="name"]').count(),3);
 });
 await check('保存新草稿r3，已发布定义、结构与任务r2继续保留',async()=>{
  initialRunCount=(await state()).runs.length;await changeDescription('按项目汇总付款；仅调整业务说明');const s=await state();assert.equal(s.revision,3);assert.equal(s.published,2);assert.equal(s.deployment.modelRevision,2);assert.equal(s.job.modelRevision,2);assert.equal(s.job.state,'ACTIVE');assert.deepEqual(s.history,[2,3]);await page.screenshot({path:path.join(out,'01-draft-and-deployed.png'),fullPage:true});
 });
 await check('版本列表包含未部署修订，比较说明差异且不伪造相邻版本',async()=>{
  await click('model-versions','model-published');assert.ok((await page.getByRole('dialog').innerText()).includes('r3'));await page.locator('#ml-left').selectOption('2');await page.locator('#ml-right').selectOption('3');await click('ml-compare');assert.ok((await page.locator('#ml-diff').innerText()).includes('业务说明'));await page.screenshot({path:path.join(out,'02-versions-and-diff.png'),fullPage:true});await close();
 });
 await check('输入等待、质量和资产失败时发布定义，不调用来源或计算',async()=>{
  await facts('WAITING');await page.evaluate(()=>{const L=DTS_MODEL_DELIVERY;window.publishProbe={source:0,preview:0};window.originalSource=L.sourceInput;window.originalPreview=DTS_M.previewTransform;L.sourceInput=function(){publishProbe.source++;return originalSource.apply(L,arguments);};DTS_M.previewTransform=function(){publishProbe.preview++;return originalPreview.apply(DTS_M,arguments);};});
  await click('ml-versions');await click('ml-publish','model-published');assert.ok((await page.getByRole('dialog').innerText()).includes('当前发布'));assert.deepEqual(await page.evaluate(()=>publishProbe),{source:0,preview:0});await page.evaluate(()=>{DTS_MODEL_DELIVERY.sourceInput=originalSource;DTS_M.previewTransform=originalPreview;});
  let s=await state();assert.equal(s.published,3);assert.equal(s.deployment.modelRevision,2);assert.equal(s.job.modelRevision,2);assert.equal(s.runs.length,initialRunCount);await close();
 });
 await check('相同定义重复发布幂等，仍不产生结构或数据运行',async()=>{
  const before=await page.evaluate(()=>DTS_MODEL_DELIVERY.state.published['model-published'].publicationVersion);await click('ml-versions');await click('ml-publish','model-published');assert.equal(await page.evaluate(()=>DTS_MODEL_DELIVERY.state.published['model-published'].publicationVersion),before);assert.equal((await state()).runs.length,initialRunCount);await close();
 });
 await check('输入等待仅阻断本次run，拒绝成功反馈且允许取消',async()=>{
  await plan('TRIAL');let s=await state(),run=s.runs[s.runs.length-1];assert.equal(run.state,'WAITING_INPUT');assert.equal(run.modelRevision,2);await click('ml-run-success',run.id);assert.ok((await page.locator('#ml-error').innerText()).includes('输入条件未就绪'));await click('ml-run-cancel',run.id);s=await state();assert.equal(s.runs[s.runs.length-1].state,'CANCELLED');assert.equal(s.published,3);assert.equal(s.job.modelRevision,2);await close();
 });
 await check('试算拒绝过大扫描预算和无效日期，运行记录不增长',async()=>{
  await facts('READY');let before=(await state()).runs.length;await plan('TRIAL',{rows:'100001'});assert.ok((await page.locator('#ml-error').innerText()).includes('试算'));assert.equal((await state()).runs.length,before);await page.locator('#ml-rows').fill('100000');await page.locator('#ml-from').fill('2026-11-03');await page.locator('#ml-to').fill('2026-11-01');await click('ml-run-create');assert.ok((await page.locator('#ml-error').innerText()).includes('起止日期'));assert.equal((await state()).runs.length,before);await close();
 });
 await check('受控试算固定r2任务，成功反馈不更新正式批次',async()=>{
  await plan('TRIAL');let s=await state(),run=s.runs[s.runs.length-1];assert.equal(run.modelRevision,2);assert.equal(run.kind,'TRIAL');await click('ml-run-success',run.id);assert.equal(await page.evaluate(()=>DTS_MODEL_DELIVERY.releaseRecord('model-published',2).dataRunId||null),null);await close();
 });
 await check('首次装载需确认，增量未配置时明确拒绝',async()=>{
  let before=(await state()).runs.length;await plan('INITIALIZE');assert.ok((await page.locator('#ml-error').innerText()).includes('首次装载'));assert.equal((await state()).runs.length,before);await page.locator('#ml-kind').selectOption('INCREMENTAL');await click('ml-run-create');assert.ok((await page.locator('#ml-error').innerText()).includes('增量策略'));assert.equal((await state()).runs.length,before);await close();
 });
 await check('明确范围补数只新增run，不新增模型版本，质量失败仍可成功反馈',async()=>{
  await plan('BACKFILL');let s=await state(),run=s.runs[s.runs.length-1];successId=run.id;await click('ml-run-success',run.id);s=await state();assert.equal(s.revision,3);assert.equal(s.published,3);assert.equal(s.runs[s.runs.length-1].state,'SUCCEEDED');assert.equal(await page.evaluate(()=>DTS_MODEL_DELIVERY.releaseRecord('model-published',2).dataRunId),successId);await page.screenshot({path:path.join(out,'03-successful-run.png'),fullPage:true});await close();
 });
 await check('最新失败与取消保留上一成功批次且终态不可重复改写',async()=>{
  await plan('BACKFILL');let s=await state(),run=s.runs[s.runs.length-1];await click('ml-run-fail',run.id);assert.equal(await page.evaluate(()=>DTS_MODEL_DELIVERY.releaseRecord('model-published',2).dataRunId),successId);assert.ok(await page.evaluate(({id})=>DTS_MODEL_DELIVERY.finishRun('model-published',id,'SUCCEEDED'),{id:run.id}));await close();
  await plan('BACKFILL');s=await state();run=s.runs[s.runs.length-1];await click('ml-run-cancel',run.id);assert.equal(await page.evaluate(()=>DTS_MODEL_DELIVERY.releaseRecord('model-published',2).dataRunId),successId);await close();
 });
 await check('运维中心准确定位同一run，保留原监控与返回入口',async()=>{
  await click('ml-runs');await click('ml-run-detail',successId);await page.getByRole('link',{name:'在任务实例监控中查看'}).click();await page.waitForURL('**/development-native.html?**');assert.ok((await page.locator('.business-view').innerText()).includes(successId));assert.ok((await page.locator('.business-view').innerText()).includes('来自模型工作台的固定版本'));assert.ok((await page.locator('.business-view').innerText()).includes('任务实例'));await page.locator('[data-d-action="instances-all"]').click();assert.ok((await page.locator('.business-view').innerText()).includes('示例数据库接入'));await page.screenshot({path:path.join(out,'04-ops-same-run.png'),fullPage:true});await page.getByRole('link',{name:'返回原模型工作台'}).click();await page.waitForFunction(()=>DTS_MODEL_DELIVERY.state.lifecycleInitialized);assert.equal(await page.evaluate(()=>DTS_M.model.id),'model-published');
 });
 await check('结构失败、等待和接入维护方不改变已有部署',async()=>{
  await click('ml-deploy');await click('ml-deploy-fail','model-published');assert.ok((await page.locator('#ml-error').innerText()).includes('失败'));assert.equal((await state()).deployment.modelRevision,2);await click('ml-deploy-wait','model-published');assert.ok((await page.locator('#ml-error').innerText()).includes('等待'));await page.locator('#ml-owner').selectOption('SOURCE_MANAGED');await click('ml-deploy-ok','model-published');assert.ok((await page.locator('#ml-error').innerText()).includes('数据接入维护'));assert.equal((await state()).deployment.modelRevision,2);await close();
 });
 await check('部署r3结构不计算、不切任务；任务另行部署后暂停再启用',async()=>{
  const count=(await state()).runs.length;await click('ml-deploy');await click('ml-deploy-ok','model-published');let s=await state();assert.equal(s.deployment.modelRevision,3);assert.equal(s.job.modelRevision,2);assert.equal(s.runs.length,count);await close();await click('ml-job');await click('ml-job-deploy','model-published');s=await state();assert.equal(s.job.modelRevision,3);assert.equal(s.job.state,'PAUSED');assert.equal(s.runs.length,count);await click('ml-job-toggle','model-published');assert.equal((await state()).job.state,'ACTIVE');await page.screenshot({path:path.join(out,'05-independent-job.png'),fullPage:true});await page.getByRole('link',{name:'在数据开发与运维中查看任务'}).click();assert.ok((await page.locator('.business-view').innerText()).includes('job-model-published-dev'));await page.getByRole('link',{name:'返回原模型工作台'}).click();await page.waitForFunction(()=>DTS_MODEL_DELIVERY.state.lifecycleInitialized);await click('model-step','design');
 });
 await check('破坏性字段变化只能进入迁移，不覆盖r3现有结构',async()=>{
  await click('model-field-remove','2');await click('model-save');await click('ml-versions');await click('ml-publish','model-published');await close();await click('ml-deploy');assert.ok((await page.getByRole('dialog').innerText()).includes('删除字段'));await click('ml-deploy-ok','model-published');assert.ok((await page.locator('#ml-error').innerText()).includes('结构变化'));assert.equal((await state()).deployment.modelRevision,3);assert.equal((await state()).job.modelRevision,3);await close();
 });
 await check('历史恢复产生更高新草稿，保留r4发布及r3部署/任务',async()=>{
  await click('ml-versions');await click('ml-fork','2');let s=await state();assert.equal(s.revision,5);assert.equal(s.published,4);assert.equal(s.deployment.modelRevision,3);assert.equal(s.job.modelRevision,3);assert.deepEqual(s.history,[2,3,4,5]);await click('model-versions','model-published');await click('ml-history','2');assert.equal(await page.evaluate(()=>DTS_M.historical),true);assert.ok(await page.locator('[data-m-action="model-save"]').isDisabled());assert.equal(await page.locator('[data-m-field="name"]').count(),3);await click('model-current','model-published');assert.equal(await page.evaluate(()=>DTS_M.model.revision),5);
 });
 await check('浏览器刷新保留独立记录，不把未运行版本标为成功',async()=>{
  await page.reload();await page.waitForFunction(()=>DTS_MODEL_DELIVERY.state.lifecycleInitialized);let s=await state();assert.equal(s.revision,5);assert.equal(s.job.modelRevision,3);assert.equal(s.published,4);assert.ok(s.runs.some(x=>x.id===successId));assert.equal(s.runs.filter(x=>x.modelRevision===4||x.modelRevision===5).length,0);
 });
 await check('验证与生产环境分开，未部署环境不能借用验证任务',async()=>{
  await click('ml-env');await page.locator('#ml-env').selectOption('prod');await click('ml-env-apply','model-published');assert.ok((await page.locator('.ml-summary').innerText()).includes('尚未部署'));await click('ml-runs');assert.ok(await page.locator('[data-m-action="ml-run-create"]').isDisabled());await close();await click('ml-env');await page.locator('#ml-env').selectOption('dev');await click('ml-env-apply','model-published');
 });
 await check('1366与390宽度工作台和版本/运行抽屉无全页横向溢出',async()=>{
  for(const width of [1366,390]){await page.setViewportSize({width,height:width===390?844:768});for(const action of [null,'ml-versions','ml-runs','ml-facts']){if(action)await click(action);const dimensions=await page.evaluate(()=>({scroll:document.documentElement.scrollWidth,width:innerWidth}));assert.ok(dimensions.scroll<=dimensions.width+1,JSON.stringify({width,action,dimensions}));await page.screenshot({path:path.join(out,'layout-'+width+'-'+(action||'workbench')+'.png'),fullPage:true});if(action)await close();}}
  await page.setViewportSize({width:1366,height:768});
 });
 await check('只读权限保留版本查阅，部署、发布和运行变更禁用',async()=>{
  await page.locator('#review-state').selectOption('disabled');await click('model-versions','model-published');assert.ok(await page.locator('[data-m-action="ml-publish"]').isDisabled());assert.ok(await page.locator('[data-m-action="ml-history"]').first().isEnabled());await close();assert.ok(await page.locator('[data-m-action="ml-deploy"]').isDisabled());await page.locator('#review-state').selectOption('default');
 });
 await check('撤回当前定义不停止r3旧任务、不删除成功批次，并拒绝新部署',async()=>{
  const before=await state();await click('model-versions','model-published');await click('ml-withdraw','model-published');assert.ok((await page.getByRole('dialog').innerText()).includes('已撤回'));await close();const after=await state();assert.equal(after.job.modelRevision,before.job.modelRevision);assert.equal(after.job.state,'ACTIVE');assert.equal(after.runs.length,before.runs.length);assert.ok(await page.evaluate(()=>DTS_MODEL_DELIVERY.deployStructure('model-published','dev','MODEL_DEPLOYED','ready')));await page.screenshot({path:path.join(out,'06-withdraw-keeps-runtime.png'),fullPage:true});
 });
 await check('保留既有历史执行记录，缺失范围和预算明确展示未知',async()=>{
  await page.evaluate(()=>{var L=DTS_MODEL_DELIVERY,record=L.releaseRecord('model-published',2);L.state.executions['model-published'].push({id:'legacy-execution-example',state:'SUCCEEDED',modelSpecId:'model-published',modelRevision:2,modelChecksum:record.modelChecksum,candidateId:record.candidate.id,createdAt:'2026-11-01T00:00:00Z',inputIdentity:{},rows:[],message:'原有格式的历史执行示例'});});await click('ml-runs');assert.ok((await page.getByRole('dialog').innerText()).includes('legacy-execution-example'));assert.ok((await page.getByRole('dialog').innerText()).includes('历史记录未登记范围'));await click('ml-run-detail','legacy-execution-example');assert.ok((await page.getByRole('dialog').innerText()).includes('历史记录未登记预算'));await close();
 });
 assert.deepEqual(errors,[]);assert.deepEqual(requests,[]);
 fs.writeFileSync(path.join(out,'result.json'),JSON.stringify({result:'PASS',browser:browser.version(),groups:checks.length,checks,console_errors:errors,backend_requests:requests,static_only:true,product_backend:'NOT_RUN',formal_build:'NOT_RUN',deployment:'NOT_RUN',customer_site_chrome95:'NOT_RUN'},null,2));
 console.log(JSON.stringify({result:'PASS',groups:checks.length,browser:browser.version()}));
} finally {await browser.close();}
