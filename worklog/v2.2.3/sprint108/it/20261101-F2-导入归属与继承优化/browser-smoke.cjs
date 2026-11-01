const fs = require('node:fs');
const assert = require('node:assert/strict');
const { chromium } = require('/tmp/dts-audit-review-20261031/node_modules/playwright-core');
const out = '/tmp/dts-import-ux-20261101';
const seed = JSON.parse(fs.readFileSync(`${out}/menu-seed.json`, 'utf8'));
let menuId = 1;
function menu(nodes, section = '', prefix = '') {
  return nodes.map(n => {
    const path = n.externalLink || `${prefix}/${n.path}`.replace(/\/{2,}/g, '/');
    return { id: menuId++, name: n.titleKey, displayName: n.title, path, icon: n.icon, deleted: false,
      metadata: JSON.stringify({ key: n.key, sectionKey: section || n.key, entryKey: n.key, titleKey: n.titleKey, title: n.title, icon: n.icon }),
      children: menu(n.children || [], section || n.key, path) };
  });
}
const menus = menu(seed.portalNavSections);
const typeDefinition = '11111111-1111-1111-1111-111111111111';
const statusDefinition = '22222222-2222-2222-2222-222222222222';
const models = [
  ['ods_patent_register','SOURCE','ODS','专利登记原始表'],
  ['dim_patent_type','DIMENSION','DWD','专利类型'],
  ['dim_patent_status','DIMENSION','DWD','专利生命周期状态'],
  ['biz_dwd_patent_register','FACT','DWD','专利登记明细'],
  ['biz_dws_patent_monthly','SUMMARY','DWS','专利月汇总'],
  ['biz_ads_patent_board','APPLICATION','ADS','专利应用'],
].map(([name,modelType,layer,displayName])=>({ dbtUniqueId:'model.patent_reverse_model.'+name, name, description:displayName,
  columns:[{name:'id',dataType:'text',description:'业务编码'}], dependencies:[],
  semantics:{modelType,layer,displayName,domainCode:'PATENT',grain:{statement:'每个业务编码一行',keys:['id']},
    ...(modelType==='DIMENSION'?{dimensionDefinitionCode:'dim_'+(name.includes('type')?typeDefinition:statusDefinition).replace(/-/g,''),dimensionDefinition:{name:displayName}}:{}),
    ...(modelType==='APPLICATION'?{consumptionScenarios:['专利监控']}:{}),
  }, conversion:{mode:'DBT_BACKED',reasonCodes:[]}}));
const inspection = { stagedPackageId:'fixture-package', inspectionProof:'fixture-proof',
  package:{schemaVersion:'1',packageId:'fixture',packageChecksum:'fixture-checksum',dbt:{projectName:'patent_reverse_model',manifestVersion:'v12',adapterType:'postgres'},models,sources:[],technicalNodes:[]},
  compatibility:{inspection:'SUPPORTED',importProjection:'IMPORTABLE',materialization:'CERTIFIED',issues:[]}};
const job = (jobId,runId=null)=>({jobId,runId,planId:'planning-public',status:'SUCCEEDED',done:6,total:6,createdAt:new Date().toISOString(),updatedAt:new Date().toISOString()});
(async()=>{
  const browser=await chromium.connectOverCDP('http://127.0.0.1:9450');
  const context=await browser.newContext({viewport:{width:1366,height:768}});
  const page=await context.newPage();
  const evidence={kind:'deployed-production-static-assets-with-isolated-api-fixtures',browser:browser.version(),chrome95:'NOT_RUN',sourceCommit:'64ad4813a98c66c536c75a0517ebf75b4ecc7933',liveBusinessWrites:false,scenarios:[],requests:[],errors:[],failedRequests:[],configurations:[]};
  page.on('pageerror',e=>evidence.errors.push(e.message));
  page.on('console',m=>{if(m.type()==='error')evidence.errors.push(m.text());});
  page.on('requestfailed',r=>evidence.failedRequests.push({path:new URL(r.url()).pathname,failure:r.failure()}));
  await page.addInitScript(()=>{
    const now=String(Date.now());
    localStorage.setItem('dts.platform.userStore',JSON.stringify({state:{userInfo:{id:'scope-reviewer',username:'scope-reviewer',fullName:'导入归属回归',roles:['ROLE_OP_ADMIN'],permissions:['modeling.manage'],enabled:true},userToken:{accessToken:'isolated-mock'}},version:0}));
    localStorage.setItem('dts.platform.session.loginTs',now);localStorage.setItem('dts.platform.session.lastActivity',now);
  });
  await page.route(u=>u.pathname.startsWith('/api/'),async route=>{
    const request=route.request(),u=new URL(request.url()),path=u.pathname,method=request.method();
    evidence.requests.push({path,method,query:u.search});
    const ok=data=>route.fulfill({status:200,contentType:'application/json',body:JSON.stringify({status:200,data,message:'OK'})});
    if(path==='/api/menu/tree')return ok(menus);
    if(path==='/api/session/status')return ok({authenticated:true,remainingSeconds:3600});
    if(path==='/api/keycloak/auth/refresh')return ok({authenticated:true,expiresIn:3600,portalExpiresIn:3600});
    if(path==='/api/modeling/authorization')return ok({canModel:true,canSelectDepartment:false,departmentCode:'1204',departments:[{code:'1204',name:'规划部'}]});
    if(path==='/api/modeling/model-specs/creation-context')return ok({planId:'planning-public',departmentCode:'1204',writable:true});
    if(path==='/api/modeling/warehouse-plans/planning-public')return ok({id:'planning-public',code:'wp_public',name:'ods_progress_measure_v2',ownerDepartmentId:'1204',lifecycleStatus:'DRAFT'});
    if(path.endsWith('/baseline/categories'))return ok({value:{domainBindings:[]}});
    if(path.endsWith('/baseline/sources'))return ok({bindings:[],totalPages:1});
    if(path==='/api/catalog/domains/tree')return ok([{id:'category',code:'BIZ',name:'业务分类',children:[{id:'project',code:'PROJECT',name:'项目管理域',lifecycleStatus:'ACTIVE'},{id:'finance',code:'FINANCE',name:'财务域',lifecycleStatus:'ACTIVE'}]}]);
    if(path==='/api/modeling/business-processes')return ok([{id:u.searchParams.get('domainId')==='finance'?'pay':'patent-process',domainId:u.searchParams.get('domainId'),name:u.searchParams.get('domainId')==='finance'?'财务付款':'专利业务',processId:'PATENT',confirmed:true,lifecycleStatus:'ACTIVE'}]);
    if(path==='/api/modeling/data-marts')return ok([{id:'mart',code:'PM',name:'项目管理数据集市',status:'CURRENT'}]);
    if(path==='/api/modeling/subject-domains')return ok([{id:'subject',martId:'mart',code:'PATENT',name:'专利主题域',status:'CURRENT'}]);
    if(path==='/api/modeling/dimension-definitions')return ok([{id:statusDefinition,systemCode:'DIM_PATENT_STATUS',name:'专利生命周期状态',domainId:'project',status:'CURRENT',revision:2}]);
    if(path.endsWith('/key-mappings'))return ok({});
    const base='/api/modeling/model-spec-imports';
    if(path===base+'/dbt/inspection-jobs')return ok(method==='POST'?job('inspection-job'):[]);
    if(path===base+'/dbt/inspection-jobs/inspection-job')return ok(job('inspection-job'));
    if(path===base+'/dbt/inspection-jobs/inspection-job/result')return ok(inspection);
    if(path===base+'/configurations'){
      evidence.configurations.push(request.postDataJSON());return ok({stagedPackageId:'fixture-package',hash:'confirmed-settings'});
    }
    if(path===base+'/dbt/preview-jobs')return ok(method==='POST'?job('preview-job','preview-run'):[]);
    if(path===base+'/dbt/preview-jobs/preview-job')return ok(job('preview-job','preview-run'));
    if(path===base+'/preview-run')return ok({runId:'preview-run',previewHash:'preview-hash',status:'PREVIEWED',summary:{total:6,ready:6,create:6,update:0,skip:0,conflict:0,blocked:0},items:models.map(m=>({dbtUniqueId:m.dbtUniqueId,action:'CREATE',conversionMode:'DBT_BACKED',proposedModelSpec:{name:m.semantics.displayName,modelType:m.semantics.modelType,layer:m.semantics.layer,domainId:'project',fields:[{name:'id'}]},issues:[]}))});
    if(method!=='GET'&&method!=='HEAD'&&path!=='/api/workbench/audit')throw Error('Unexpected write '+method+' '+path);
    return ok([]);
  });
  try{
    await page.goto('https://bi.test.yuzhicloud.com/#/data-modeling/dimensions/reverse');
    await page.getByRole('button',{name:'快速开始',exact:true}).click();
    await page.getByLabel('选择 dbt ZIP',{exact:true}).setInputFiles({name:'patent-fixture.zip',mimeType:'application/zip',buffer:Buffer.from('isolated fixture, API inspection is mocked')});
    await page.getByRole('button',{name:'开始识别',exact:true}).click();
    const scope=page.locator('details[aria-label="部门公共层与数据来源"]');
    await scope.waitFor({timeout:30000});
    assert((await scope.innerText()).includes('规划部公共层'));
    assert.equal(await scope.locator('.dmx-reverse-plan select').count(),0);
    assert(!(await page.locator('body').innerText()).includes('ods_progress_measure_v2'));
    assert(!evidence.requests.some(r=>r.path==='/api/modeling/warehouse-plans'));
    evidence.scenarios.push({name:'fixed current department public layer hides legacy ODS-named plan and offers no alternate plan',result:'PASS'});
    await page.getByLabel('整包数据域',{exact:true}).selectOption('project');
    await page.getByLabel('整包业务过程',{exact:true}).selectOption('patent-process');
    await page.getByLabel('整包数据集市',{exact:true}).selectOption('mart');
    await page.getByLabel('整包主题域',{exact:true}).selectOption('subject');
    await page.getByLabel('整包发布密级',{exact:true}).selectOption('INTERNAL');
    const advanced=page.locator('details[aria-label="分组差异设置（可选）"]');
    assert.equal(await advanced.getAttribute('open'),null);
    assert((await page.locator('[aria-label="维度定义引用"]').innerText()).includes('专利类型'));
    assert(!(await page.locator('body').innerText()).includes('3 个未确认'));
    await page.getByLabel('维度定义键 dim_'+typeDefinition.replace(/-/g,''),{exact:true}).selectOption(typeDefinition);
    await page.getByLabel('维度定义键 dim_'+statusDefinition.replace(/-/g,''),{exact:true}).selectOption(statusDefinition);
    await page.screenshot({path:out+'/desktop.png',fullPage:false});
    const settings=page.locator('details[aria-label="业务归属与发布设置"]');
    await settings.screenshot({path:out+'/settings-desktop.png'});
    await page.setViewportSize({width:768,height:900});
    const widths=await page.evaluate(()=>({viewport:document.documentElement.clientWidth,document:document.documentElement.scrollWidth}));
    assert(widths.document<=widths.viewport+1,JSON.stringify(widths));
    await page.screenshot({path:out+'/narrow.png',fullPage:false});
    await settings.screenshot({path:out+'/settings-narrow.png'});
    evidence.scenarios.push({name:'desktop and narrow settings retain readable public layer, inherited defaults and named dimension references',result:'PASS',widths});
    await page.setViewportSize({width:1366,height:768});
    await page.getByRole('button',{name:'生成预览',exact:true}).click();
    await page.getByText('导入预览',{exact:true}).waitFor();
    const validate=payload=>{
      assert.equal(payload.context.planId,'planning-public');
      assert.deepEqual(payload.context.domainMappings,{PATENT:'project'});
      assert.equal(payload.semanticOverrides.length,6);
      assert(payload.semanticOverrides.every(m=>m.domainId==='project'));
      const fact=payload.semanticOverrides.find(m=>m.modelType==='FACT');
      const app=payload.semanticOverrides.find(m=>m.modelType==='APPLICATION');
      assert.equal(fact.businessProcessId,'patent-process');
      assert.equal(app.dataMartId,'mart');assert.equal(app.subjectDomainId,'subject');
    };
    validate(evidence.configurations[0]);
    evidence.scenarios.push({name:'real wizard request preserves batch domain for all six keyed models and FACT/APPLICATION context',result:'PASS'});
    await page.getByRole('button',{name:'上一步',exact:true}).click();
    await advanced.locator('summary').click();
    await page.getByLabel('数据域键 PATENT',{exact:true}).selectOption('finance');
    await page.getByLabel('数据域键 PATENT',{exact:true}).selectOption('');
    await page.getByRole('button',{name:'生成预览',exact:true}).click();
    await page.getByText('导入预览',{exact:true}).waitFor();
    validate(evidence.configurations[1]);
    assert(!evidence.configurations[1].context.keyMappings.DOMAIN);
    evidence.scenarios.push({name:'clearing a group difference resumes batch inheritance without blank target IDs',result:'PASS'});
    assert.deepEqual(evidence.errors,[]);assert.deepEqual(evidence.failedRequests,[]);
    evidence.result='PASS';
  }catch(e){evidence.result='FAIL';evidence.failure=e.stack;console.error(e.stack);await page.screenshot({path:out+'/failure.png',fullPage:true});process.exitCode=1;}
  finally{fs.writeFileSync(out+'/browser-evidence.json',JSON.stringify(evidence,null,2));console.log(JSON.stringify({result:evidence.result,scenarios:evidence.scenarios,errors:evidence.errors,failedRequests:evidence.failedRequests}));await context.close();await browser.close();}
})();
