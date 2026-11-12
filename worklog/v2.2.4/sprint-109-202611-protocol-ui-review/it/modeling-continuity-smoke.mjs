import {createRequire} from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
const require=createRequire(import.meta.url),{chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'playwright');
const base=process.env.DTS_REVIEW_BASE||'http://127.0.0.1:8765/demo',out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/s109-modeling-continuity';fs.mkdirSync(out,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const context=await browser.newContext({viewport:{width:1600,height:1000}}),page=await context.newPage(),errors=[],backend=[],checks=[];page.setDefaultTimeout(8000);
page.on('console',message=>{if(message.type()==='error')errors.push(message.text());});page.on('dialog',dialog=>dialog.accept());page.on('pageerror',error=>errors.push(error.message));
page.on('request',request=>{if(['xhr','fetch','websocket'].includes(request.resourceType())||!request.url().startsWith(new URL(base).origin)&&!request.url().startsWith('data:'))backend.push(request.url());});
const go=(view='dimensions-workbench')=>page.goto(base+'/modeling-native.html?view='+view,{waitUntil:'load'}),click=(action,id)=>page.locator('[data-m-action="'+action+'"]'+(id?'[data-id="'+id+'"]':'')).first().click(),saveDialog=()=>page.locator('button[form="m-dialog-form"]').click();
async function reset(){await go();await page.getByRole('button',{name:'重置示例',exact:true}).click();await page.waitForLoadState('load');await page.waitForFunction(()=>Boolean(window.DTS_M));}
async function check(name,run){await run();assert.deepEqual(errors,[]);checks.push({name,result:'PASS'});console.log('PASS',name);}
async function change(locator,value){await locator.fill(value);await locator.dispatchEvent('change');}
try{
await check('静态会话可跨页保存新数据元，重置恢复固定基线',async()=>{
 await go('standards-fields');assert.equal(await page.evaluate(()=>typeof window.DTS_SESSION),'object');
 await click('standard-create');for(const [key,value] of Object.entries({name:'项目预算核对金额',code:'project_budget_check_amount',dataType:'DECIMAL',domain:'项目资金域',description:'测试预算口径',source:'项目预算台账',precision:'18',scale:'2'}))await page.locator('#m-'+key).fill(value);await saveDialog();
 await page.goto(base+'/governance-native.html?view=standard-package');assert.ok(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.fields.some(row=>row.code==='project_budget_check_amount')));
 await go();await click('model-open','model-draft');assert.ok((await page.locator('[data-m-field="standard"]').first().innerText()).includes('项目预算核对金额 · project_budget_check_amount · v1'));
 await reset();assert.equal(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.fields.some(row=>row.code==='project_budget_check_amount')),false);
});
await check('模型字段保留密级、来源、长度精度、码表、冗余与列设置',async()=>{
 await click('model-open','model-draft');const text=await page.locator('.model-field-editor').innerText();for(const name of ['字段密级','来源字段','原始物理类型','长度 / 精度','参考码表版本','冗余来源','字段显示设置','批量字段密级','移除空白字段'])assert.ok(text.includes(name),name);
 await page.locator('.model-field-settings summary').click();await page.getByLabel('显示原始物理类型',{exact:true}).uncheck();assert.equal(await page.locator('.model-field-editor thead').innerText().then(text=>text.includes('原始物理类型')),false);
 await click('field-column-down','name');assert.ok(await page.locator('.model-field-settings').evaluate(element=>element.open));
 await page.getByLabel('显示原始物理类型',{exact:true}).check();await page.locator('.model-field-settings summary').click();
});
await check('不兼容标准不会覆盖原绑定，模型保存与标准映射双向一致',async()=>{
 await page.locator('[data-m-field="standard"][data-index="0"]').selectOption('field-amount@2');assert.ok((await page.locator('#m-error').innerText()).includes('数据类型不一致'));assert.equal(await page.locator('[data-m-field="standard"][data-index="0"]').inputValue(),'field-id@1');
 await page.locator('[data-m-field="standard"][data-index="2"]').selectOption('field-project@1');await click('model-save');
 await go('standards-mappings');const row=page.locator('tr').filter({has:page.locator('[data-m-action="standard-edit"][data-id="binding:model-draft:project_code"]')});assert.ok((await row.innerText()).includes('项目编码'));
 await click('standard-edit','binding:model-draft:project_code');await page.locator('#m-standardId').selectOption('');await saveDialog();
 await go();await click('model-open','model-draft');assert.equal(await page.locator('[data-m-field="standard"][data-index="2"]').inputValue(),'');
 await go('standards-mappings');assert.ok(await page.locator('[data-m-action="standard-edit"][data-id="mapping-published"]').isDisabled());
});
await check('可视化转换恢复来源、映射、类型、过滤、关联、聚合和去重',async()=>{
 await reset();await click('model-open','model-draft');await click('model-step','implementation');const text=await page.locator('.model-transform').innerText();for(const label of ['基础来源','来源字段','类型转换','过滤条件','关联关系','聚合来源','去重键','分组字段'])assert.ok(text.includes(label),label);
 await page.locator('[data-transform="cast"][data-field="amount"]').selectOption('decimal');await click('transform-filter-add');
 await change(page.locator('[data-transform="filterField"]'),'amount');await page.locator('[data-transform="filterOperator"]').selectOption('GTE');await page.locator('[data-transform="filterType"]').selectOption('NUMBER');await change(page.locator('[data-transform="filterValue"]'),'100000');
 await click('transform-preview');assert.deepEqual(await page.evaluate(()=>({input:window.DTS_M.transformPreview.inputCount,count:window.DTS_M.transformPreview.rows.length,errors:window.DTS_M.transformPreview.errors})),{input:35,count:20,errors:[]});
 await click('transform-join-add');await page.locator('[data-transform="joinType"]').selectOption('INNER');await click('transform-preview');assert.equal(await page.evaluate(()=>window.DTS_M.transformPreview.rows[0].__source['src_1.name']),'示例园区建设项目');
 await click('model-save');await go();await click('model-open','model-draft');await click('model-step','implementation');assert.equal(await page.locator('[data-transform="filterValue"]').inputValue(),'100000');assert.equal(await page.locator('[data-transform="joinType"]').inputValue(),'INNER');
});
await check('无效金额阻止可用预览，不改零、不修改原始台账',async()=>{
 await page.evaluate(()=>{window.DTS_PROJECT_BUDGET.payments[0].amount='无效金额';});await click('transform-preview');assert.ok((await page.locator('.model-transform [role="alert"]').innerText()).includes('未生成可用结果'));assert.ok((await page.locator('.model-transform').innerText()).includes('无效金额'));assert.equal(await page.evaluate(()=>window.DTS_PROJECT_BUDGET.payments[0].amount),'无效金额');
});
await check('业务分组求和与去重计数可预览，金额与项目台账对账一致',async()=>{
 await reset();await click('model-create');await page.locator('#m-kind').selectOption('汇总表');await page.locator('#m-name').fill('项目付款汇总预览');await page.locator('#m-code').fill('dws_project_preview');await saveDialog();await page.locator('#m-description').fill('按项目汇总固定付款台账');
 await page.locator('#m-insert-count').fill('2');await click('model-field-add');
 await page.locator('[data-m-field="name"][data-index="0"]').fill('project_code');await page.locator('[data-m-field="label"][data-index="0"]').fill('项目编码');await page.locator('[data-m-field="name"][data-index="1"]').fill('amount');await page.locator('[data-m-field="label"][data-index="1"]').fill('实际付款金额');await page.locator('[data-m-field="type"][data-index="1"]').selectOption('DECIMAL');
 await click('model-step','implementation');await page.locator('[data-transform="source"]').selectOption('public.dwd_project_payment');await click('transform-map');await page.locator('[data-transform="group"][data-field="project_code"]').check();await page.locator('[data-transform="aggregation"][data-field="amount"]').selectOption('SUM');await click('transform-preview');
 assert.deepEqual(await page.evaluate(()=>window.DTS_M.transformPreview.rows.map(row=>Math.round(row.amount*100))),[240000000,220000000,140000000]);assert.deepEqual(await page.evaluate(()=>window.DTS_M.transformPreview.errors),[]);
 await page.locator('[data-transform="aggregation"][data-field="amount"]').selectOption('COUNT_DISTINCT');await click('transform-preview');assert.deepEqual(await page.evaluate(()=>window.DTS_M.transformPreview.rows.map(row=>row.amount)),[1,1,2]);
});
await check('存储损坏和拒绝写入可见，不冒充跨页保存成功',async()=>{
 const broken=await context.newPage();broken.on('dialog',dialog=>dialog.accept());await broken.goto(base+'/assets/favicon.svg');await broken.evaluate(()=>sessionStorage.setItem('dts-s109-static-review-v1','{'));await broken.goto(base+'/modeling-native.html?view=dimensions-workbench');assert.ok((await broken.locator('#demo-session-message').innerText()).includes('无法读取'));assert.equal(await broken.evaluate(()=>window.DTS_SESSION.save()),false);await broken.getByRole('button',{name:'重置示例',exact:true}).click();await broken.waitForFunction(()=>Boolean(window.DTS_M));assert.ok(!(await broken.locator('#demo-session-message').innerText()).includes('无法读取'));await broken.close();await reset();
 const denied=await browser.newContext();await denied.addInitScript(()=>{Object.defineProperty(window,'sessionStorage',{get(){throw new DOMException('review storage denied','SecurityError');}});});const privatePage=await denied.newPage();await privatePage.goto(base+'/modeling-native.html?view=dimensions-workbench');assert.ok((await privatePage.locator('#demo-session-message').innerText()).includes('禁止保存'));assert.equal(await privatePage.evaluate(()=>window.DTS_SESSION.save()),false);await denied.close();
});
await check('只读状态保留字段显示偏好，阻止字段和转换修改；宽窄屏局部滚动',async()=>{
 await reset();await click('model-open','model-draft');await page.locator('#review-state').selectOption('disabled');assert.ok(await page.locator('[data-m-field="name"]').first().isDisabled());await page.locator('.model-field-settings summary').click();assert.ok(await page.getByLabel('显示来源字段',{exact:true}).isEnabled());await page.locator('#review-state').selectOption('default');
 for(const width of [1600,768,390]){await page.setViewportSize({width,height:1000});assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));await page.screenshot({path:path.join(out,'model-fields-'+width+'.png'),fullPage:true});}
 await page.setViewportSize({width:1600,height:1000});await click('model-step','implementation');await page.screenshot({path:path.join(out,'visual-transform.png'),fullPage:true});
});
assert.deepEqual(backend,[]);fs.writeFileSync(path.join(out,'modeling-continuity-verification.json'),JSON.stringify({result:'PASS',groups:checks.length,checks,browser:browser.version(),console_errors:errors,backend_requests:backend,scope:'static session and model UI only',product_backend:'NOT_RUN',deployment:'NOT_RUN',customer_chrome95:'NOT_RUN'},null,2));console.log(JSON.stringify({result:'PASS',groups:checks.length,browser:browser.version()}));
}finally{await browser.close();}
