import {createRequire} from 'node:module';
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
const require=createRequire(import.meta.url),{chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'playwright');
const base=process.env.DTS_REVIEW_BASE||'http://127.0.0.1:8765/demo',out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/s109-standard-chain-browser';fs.mkdirSync(out,{recursive:true});
const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
const context=await browser.newContext({viewport:{width:1600,height:1000},acceptDownloads:true}),page=await context.newPage(),errors=[],backend=[],checks=[];page.setDefaultTimeout(8000);
page.on('dialog',dialog=>dialog.accept());page.on('pageerror',error=>errors.push(error.message));page.on('console',message=>{if(message.type()==='error')errors.push(message.text());});
page.on('request',request=>{if(['xhr','fetch','websocket'].includes(request.resourceType())||!request.url().startsWith(new URL(base).origin)&&!request.url().startsWith('data:')&&!request.url().startsWith('blob:'))backend.push(request.url());});
const model=(view='standards-fields')=>page.goto(base+'/modeling-native.html?view='+view,{waitUntil:'load'}),gov=view=>page.goto(base+'/governance-native.html?view='+view,{waitUntil:'load'}),m=(action,id)=>page.locator('[data-m-action="'+action+'"]'+(id?'[data-id="'+id+'"]':'')).first().click(),g=(action,id)=>page.locator('[data-g-action="'+action+'"]'+(id?'[data-id="'+id+'"]':'')).first().click(),doc=(action,id,version)=>page.locator('[data-doc-action="'+action+'"]'+(id?'[data-id="'+id+'"]':'')+(version!=null?'[data-version="'+version+'"]':'')).first().click(),saveM=()=>page.locator('button[form="m-dialog-form"]').click();
async function reset(){await model();await page.getByRole('button',{name:'重置示例',exact:true}).click();await page.waitForLoadState('load');await page.waitForFunction(()=>Boolean(window.DTS_M));}
async function check(name,run){await run();assert.deepEqual(errors,[]);checks.push({name,result:'PASS'});console.log('PASS',name);}
async function applyPackage(){await gov('standard-package');await g('package-example');await g('package-apply');}
try{
await check('制度文件与标准双向关联，字段台账不再内嵌第二份标准清单',async()=>{
 await model();assert.equal(await page.locator('.document-library').count(),1);assert.equal(await page.locator('iframe[src*="standards.html"]').count(),0);assert.equal(await page.locator('[data-doc-action="detail"]').count(),3);
 await doc('detail','doc-project-standard');assert.ok((await page.getByRole('dialog').innerText()).includes('实际付款金额'));await page.locator('[data-close-drawer]').first().click();await m('standard-detail','field-amount');assert.ok((await page.getByRole('dialog').innerText()).includes('项目资金数据标准管理办法 v2'));
 await page.goto(base+'/standards.html');assert.equal(await page.locator('[data-panel="fields"]').count(),0);assert.equal(await page.locator('.document-library').count(),1);
});
await check('制度文件同时列出数据元与码表，链接定位实际标准详情',async()=>{
 await reset();await doc('detail','doc-project-standard');assert.ok((await page.getByRole('dialog').innerText()).includes('CURRENCY'));await page.locator('[data-close-drawer]').first().click();
 await page.locator('.document-library a[href*="codeId=code-currency"]').click();assert.ok((await page.getByRole('dialog').innerText()).includes('CURRENCY'));await page.locator('[data-close-drawer]').first().click();
 await model('standards-fields');await page.locator('.document-library a[href*="elementId=field-amount"]').click();assert.ok((await page.getByRole('dialog').innerText()).includes('实际付款金额'));
 await page.evaluate(()=>{window.DTS_MODELING_DATA.standards.fields.forEach(field=>{field.basisDocuments=[];});window.DTS_SESSION.save();});await model('standards-fields');await doc('edit','doc-project-standard');await page.locator('#doc-maintenance').selectOption('删除');await page.getByLabel('维护原因',{exact:true}).fill('仅有码表引用时仍需阻止删除');await page.getByRole('button',{name:'保存送审示例',exact:true}).click();assert.ok((await page.locator('#document-error').innerText()).includes('码表'));await page.keyboard.press('Escape');await reset();
});
await check('固定标准包结果列出新增对象，数据元和码表跨页可见且互相关联',async()=>{
 await reset();await applyPackage();const body=await page.locator('.business-view').innerText();for(const value of ['项目类型','project_type','PROJECT_TYPE'])assert.ok(body.includes(value),value);
 await page.getByRole('link',{name:'返回数据元',exact:true}).last().click();assert.ok((await page.locator('.m-table').first().innerText()).includes('项目类型'));
 await model('standards-codes');await m('code-detail','code-project-type');const detail=await page.getByRole('dialog').innerText();for(const value of ['PARK','SYSTEM','DATACENTER','引用数据元','项目类型'])assert.ok(detail.includes(value),value);
});
await check('重复导入按编码跳过，回滚有引用时阻止，解除引用后移除本批新增对象',async()=>{
 const runId=await page.evaluate(()=>window.DTS_GOVERNANCE_DATA.packageRuns.find(run=>run.newObjects&&run.newObjects.length===2).id);
 await applyPackage();assert.ok((await page.locator('.business-view').innerText()).includes('已存在，保留原定义'));assert.equal(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.fields.filter(field=>field.code==='project_type').length),1);
 await model('dimensions-workbench');await m('model-open','model-draft');await m('model-field-add');await page.locator('[data-m-field="name"][data-index="6"]').fill('project_type');await page.locator('[data-m-field="label"][data-index="6"]').fill('项目类型');await page.locator('[data-m-field="standard"][data-index="6"]').selectOption('field-project-type@1');await m('model-save');
 await gov('standard-package');await g('package-tab','history');await g('package-rollback',runId);assert.ok((await page.getByRole('dialog').innerText()).includes('已被模型字段引用'));
 await model('dimensions-workbench');await m('model-open','model-draft');await m('model-field-remove','6');await m('model-save');
 await gov('standard-package');await g('package-tab','history');await g('package-rollback',runId);assert.equal(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.fields.some(field=>field.code==='project_type')),false);assert.equal(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.codes.some(code=>code.code==='PROJECT_TYPE')),false);
});
let unaffected,historical;
await check('编辑保存先预览影响，确认后生成v3并使模型与映射显示请核对',async()=>{
 await reset();unaffected=await page.evaluate(()=>JSON.stringify(window.DTS_QUALITY_DATA.rules.filter(rule=>!rule.standardElementId||rule.standardElementId==='field-currency')));historical=await page.evaluate(()=>JSON.stringify(window.DTS_QUALITY_DATA.runs));
 await m('standard-edit','field-amount');await page.locator('#m-description').fill('实际付款金额，按项目资金口径核对');await page.locator('#m-maximum').fill('300000');await saveM();assert.equal(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.fields.find(field=>field.id==='field-amount').version),2);
 const impact=await page.getByRole('dialog').innerText();for(const name of ['项目付款明细','项目付款汇总','实际付款金额完整性','实际付款金额范围'])assert.ok(impact.includes(name),name);await page.locator('#m-reason').fill('完善项目实际付款金额范围检查');await saveM();assert.equal(await page.evaluate(()=>window.DTS_MODELING_DATA.standards.fields.find(field=>field.id==='field-amount').version),3);
 await model('dimensions-workbench');await m('model-open','model-draft');assert.ok((await page.locator('[data-m-field="standard"][data-index="1"]').innerText()).includes('当前 v3，请核对'));await m('model-step','build');await m('model-check');assert.ok((await page.getByRole('dialog').innerText()).includes('STALE'));assert.ok((await page.getByRole('dialog').innerText()).includes('未执行后台检查'));await page.locator('[data-close-drawer]').first().click();await model('standards-mappings');assert.equal(await page.locator('[data-binding-check="STALE"]').count(),2);
});
await check('规则同步先展示差异，确认后只升级关联规则，历史与未影响规则保持原样',async()=>{
 await gov('quality-rule-list&standardId=field-amount&sync=1');await page.getByRole('dialog').waitFor();let text=await page.getByRole('dialog').innerText();assert.ok(text.includes('待同步'));assert.ok(text.includes('300000'));assert.equal(await page.locator('[data-standard-sync-rule]').count(),2);
 await page.locator('button[form="g-dialog-form"]').click();assert.equal(await page.evaluate(()=>window.DTS_QUALITY_DATA.rules.find(rule=>rule.id==='rule-amount-range').version),3);assert.equal(await page.evaluate(()=>window.DTS_QUALITY_DATA.rules.find(rule=>rule.id==='rule-amount-range').standardElementVersion),3);
 assert.equal(await page.evaluate(()=>JSON.stringify(window.DTS_QUALITY_DATA.rules.filter(rule=>!rule.standardElementId||rule.standardElementId==='field-currency'))),unaffected);assert.equal(await page.evaluate(()=>JSON.stringify(window.DTS_QUALITY_DATA.runs)),historical);
 await g('q-rule-open','rule-amount-range');text=await page.locator('.business-view').innerText();assert.ok(text.includes('v1'));assert.ok(text.includes('v2'));assert.ok(text.includes('run-project-amount-v1'));await g('q-run-open','run-project-amount-v1');const history=await page.locator('.business-view').innerText();assert.ok(history.includes('当时的标准版本'));assert.ok(history.includes('v2'));assert.ok(!(await page.locator('.q-body pre').innerText()).includes('300000'));
 await model('dimensions-workbench');await m('model-open','model-draft');await page.locator('[data-m-field="standard"][data-index="1"]').selectOption('field-amount@3');await m('model-save');await model('standards-mappings');assert.equal(await page.locator('[data-binding-check="STALE"]').count(),1);
});
await check('文件送审前后可下载原始字节，格式不符被拒绝，删除有依据引用的文件受阻',async()=>{
 await reset();await doc('edit','doc-project-standard');await page.locator('#doc-file').setInputFiles({name:'wrong.doc',mimeType:'application/msword',buffer:Buffer.from('not an office file')});await page.waitForFunction(()=>document.getElementById('doc-file-feedback').textContent.includes('不符'));await page.locator('textarea[name="reason"]').fill('文件格式反例');await page.locator('button[form="document-form"]').click();assert.ok((await page.locator('#document-error').innerText()).includes('格式一致'));await page.locator('[data-close-drawer]').first().click();
 await doc('edit','doc-project-standard');await page.locator('#doc-maintenance').selectOption('删除');await page.locator('textarea[name="reason"]').fill('删除引用反例');await page.locator('button[form="document-form"]').click();assert.ok((await page.locator('#document-error').innerText()).includes('删除被阻止'));await page.locator('[data-close-drawer]').first().click();
 const sample=fs.readFileSync(new URL('../features/F1-协议差距界面补齐与评审/demo/assets/report-sample.docx',import.meta.url));
 await doc('edit','doc-project-standard');await page.locator('#doc-file').setInputFiles({name:'项目资金制度-v3.docx',mimeType:'application/vnd.openxmlformats-officedocument.wordprocessingml.document',buffer:sample});await page.waitForFunction(()=>document.getElementById('doc-file-feedback').textContent.includes('核对通过'));await page.locator('textarea[name="reason"]').fill('制度文件新版本评审示例');await page.locator('button[form="document-form"]').click();
 let pending=page.waitForEvent('download');await doc('download','doc-project-standard',2);let download=await pending;assert.equal(fs.readFileSync(await download.path()).subarray(0,8).toString('hex'),'d0cf11e0a1b11ae1');
 await doc('review','doc-project-standard');await doc('approve','doc-project-standard');pending=page.waitForEvent('download');await doc('download','doc-project-standard',3);download=await pending;assert.equal(createHash('sha256').update(fs.readFileSync(await download.path())).digest('hex'),createHash('sha256').update(sample).digest('hex'));
});
await check('标准关系图包括制度文件、码表、模型和质量规则，类型筛选可用',async()=>{
 await model('graphs-standards');for(const kind of ['制度文件','码表','质量规则']){await page.getByLabel('关注对象类型',{exact:true}).selectOption(kind);assert.ok(await page.locator('.m-node').count()>0);assert.ok((await page.locator('.m-node').first().innerText()).includes(kind));}await page.getByLabel('关注对象类型',{exact:true}).selectOption('');const relation=await page.evaluate(()=>({nodes:DTS_M.graphNodes(),edges:DTS_M.graphEdges()})),ids=new Set(relation.nodes.map(node=>node.id));for(const kind of ['制度文件','码表','标准','模型','质量规则'])assert.ok(relation.nodes.some(node=>node.kind===kind),kind);assert.equal(ids.size,relation.nodes.length);assert.ok(relation.edges.every(edge=>ids.has(edge[0])&&ids.has(edge[1])));const bindings=await page.evaluate(()=>DTS_MODEL_FLOW.bindingRows());for(const binding of bindings)assert.ok(relation.edges.some(edge=>edge[1]===binding.modelId&&relation.nodes.some(node=>node.id===edge[0]&&node.resource.type==='standard'&&node.resource.id===binding.standardId&&node.resource.version===binding.version)));
});
await check('只读与三种宽度保留，文件与数据元操作不越过静态角色限制',async()=>{
 for(const width of [1600,768,390]){await page.setViewportSize({width,height:1000});await model();assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1));await page.evaluate(()=>scrollTo(0,0));await page.screenshot({path:path.join(out,'standard-chain-'+width+'.png'),fullPage:true});}
 await page.locator('#review-state').selectOption('disabled');assert.ok(await page.locator('[data-doc-action="new"]').isDisabled());assert.ok(await page.locator('[data-m-action="standard-create"]').isDisabled());await page.locator('#review-state').selectOption('default');assert.ok(await page.locator('[data-doc-action="new"]').isEnabled());
});
assert.deepEqual(backend,[]);fs.writeFileSync(path.join(out,'standard-chain-verification.json'),JSON.stringify({result:'PASS',groups:checks.length,checks,browser:browser.version(),console_errors:errors,backend_requests:backend,scope:'static standard chain only',selected_zip_parsing:'NOT_IMPLEMENTED_FIXED_CONTENT_EXPLICIT',office_validation:'HEADER_ONLY_NOT_PRODUCTION_ACCEPTANCE',product_backend:'NOT_RUN',deployment:'NOT_RUN',customer_chrome95:'NOT_RUN'},null,2));console.log(JSON.stringify({result:'PASS',groups:checks.length,browser:browser.version()}));
}finally{await browser.close();}
