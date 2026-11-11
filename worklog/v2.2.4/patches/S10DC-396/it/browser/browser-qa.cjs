const fs=require("fs"),path=require("path"),assert=require("assert");
const {chromium}=require(process.env.PLAYWRIGHT_PACKAGE||"/tmp/s109-playwright140/package");
const out=__dirname;
const base=process.env.BASE_URL||"http://127.0.0.1:39695";
const PLAN="20000000-0000-0000-0000-000000000396",DOMAIN="30000000-0000-0000-0000-000000000396";
const names=["ods_budget_v2","ods_material_info_v2","ods_quality_issue_v2","ods_quality_measure_v2","ods_tech_state_measure_v2","ods_project_subject_domain_v2","ods_progress_measure_v2","ods_risk_info_v2","ods_risk_measure_v2","ods_tech_state_v2","biz_dwd_budget_v2","biz_dwd_quality_issue_v2","biz_dwd_project_node_v2","biz_dwd_tech_state_v2"];
const models=names.map((name,i)=>({
 contractVersion:2,id:"10000000-0000-0000-0000-"+String(i+1).padStart(12,"0"),planId:PLAN,domainId:DOMAIN,
 modelType:i<10?"SOURCE":"FACT",layer:i<10?"ODS":"DWD",warehouseLayerCode:i<10?"ODS":"DWD",name,description:"396自动化测试数据",
 implementationMode:"DBT_MANAGED",materialization:"table",businessActivityRef:null,consumptionScenario:null,
 grain:{statement:"一条源记录",keys:["id"]},factShape:null,timeSemantics:null,generationStrategy:null,dimensionProfile:null,
 dimensionDefinitionRef:null,status:"DRAFT",revision:1,checksum:"a".repeat(64),createdAt:"2026-11-11T00:00:00Z",updatedAt:"2026-11-11T00:00:00Z",
 compatibilityMode:"CANONICAL",legacyRefs:null,dataMartId:null,variantCode:null,implementationPolicy:null,
 fields:[{name:"id",displayName:"标识",dataType:"bigint",nullable:false,role:"KEY"}],sourceRefs:[],dependsOn:[],dimensionRefs:[],metricRefs:[],standardBindings:[]
}));
function progress(m){
 const i=models.indexOf(m);
 let state=i<2||i===10?"NOT_READY":i<5||i===11?"NEEDS_ATTENTION":i===12?"PROCESSING":"READY";
 let message=state==="NOT_READY"?"尚未接入当前模型表":state==="NEEDS_ATTENTION"?"字段超长，拒绝 1 行":state==="PROCESSING"?"正在构建数据":"接入成功";
 let taskId=state==="NEEDS_ATTENTION"?48:null;
 let upstreams=[];
 if(i===10){message="等待 ods_budget_v2 接入数据；尚未接入当前模型表";upstreams=[{modelSpecId:models[0].id,tableName:names[0],state:"NOT_READY",reasonCode:"ODS_NOT_INGESTED",message:"尚未接入当前模型表",taskId:null,executionId:null}];}
 if(i===11){message="上游 ods_quality_issue_v2：字段超长，拒绝 1 行";taskId=null;upstreams=[{modelSpecId:models[2].id,tableName:names[2],state:"NEEDS_ATTENTION",reasonCode:"ODS_ROWS_REJECTED",message:"字段超长，拒绝 1 行",taskId:48,executionId:71}];}
 return {state,message,taskId,executionId:taskId?71:null,reasonCode:state==="NOT_READY"?"ODS_NOT_INGESTED":state==="NEEDS_ATTENTION"?"ODS_ROWS_REJECTED":"TEST",upstreams,observedAt:null};
}
function summary(m){return {modelSpecId:m.id,modelRevision:1,modelChecksum:m.checksum,readState:"OK",reasonCode:null,
 build:{state:"SUCCEEDED",modelSpecId:m.id,modelRevision:1,modelChecksum:m.checksum,implementationRevision:1,implementationChecksum:m.checksum,
 buildMode:m.layer==="ODS"?"SCHEMA_ONLY":"DATA_BUILD",environment:"dev",candidateId:null,runGroupId:null,targetRelation:"public."+m.name,matchesCurrentTarget:true,observedAt:null},
 publishedReadState:"OK",published:{releaseId:m.id,modelRevision:1,environment:"dev",publishedAt:"2026-11-11T00:00:00Z"},waitingFor:[],progress:progress(m)};}
function menuTree(){
 const seed=JSON.parse(fs.readFileSync(path.join(out,"menu-seed.json"),"utf8"));let n=0;
 const map=(node,section,parent="")=>({id:++n,name:node.titleKey,displayName:node.title,path:node.externalLink||(parent+"/"+node.path).replace(/\/{2,}/g,"/"),icon:node.icon,deleted:false,
 metadata:JSON.stringify({key:node.key,sectionKey:section,entryKey:node.key,titleKey:node.titleKey,title:node.title,icon:node.icon}),
 children:(node.children||[]).map(c=>map(c,section,node.externalLink||(parent+"/"+node.path).replace(/\/{2,}/g,"/")))});
 return seed.portalNavSections.map(node=>map(node,node.key));
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_EXECUTABLE||"/tmp/s109-chromium95/chrome-linux/chrome",headless:true,args:["--no-sandbox"]});
 const context=await browser.newContext({viewport:{width:1366,height:768},ignoreHTTPSErrors:true});
 const page=await context.newPage();const errors=[],requests=[],defaults=[];
 let failSummary=false;
 page.on("pageerror",e=>errors.push(e.message));
 page.on("console",m=>{if(m.type()==="error")errors.push(m.text());});
 await context.addInitScript(()=>{
  localStorage.setItem("dts.platform.userStore",JSON.stringify({state:{userInfo:{username:"396-qa",fullName:"自动化测试数据",roles:["ROLE_OP_ADMIN"],permissions:["modeling.manage"],enabled:true},userToken:{accessToken:"fixture-396"}},version:0}));
  localStorage.setItem("dts.platform.session.loginTs",String(Date.now()));localStorage.setItem("dts.platform.session.lastActivity",String(Date.now()));
 });
 await context.route("**/api/**",async route=>{
  const u=new URL(route.request().url()),p=u.pathname.replace(/^\/platform/,"").replace(/^\/api/,"");requests.push(p);
  const send=data=>route.fulfill({status:200,contentType:"application/json",body:JSON.stringify({status:200,data,message:"OK"})});
  let body={};try{body=route.request().postDataJSON()||{};}catch{}
  const ids=body.modelSpecIds||models.map(m=>m.id), selected=models.filter(m=>ids.includes(m.id));
  if(p==="/session/status")return send({authenticated:true,remainingSeconds:3600});
  if(p==="/menu/tree")return send(menuTree());
  if(p==="/modeling/authorization")return send({canModel:true,canReleaseModels:true,canSelectDepartment:false,departmentCode:"PJM",departments:[{code:"PJM",name:"信息部"}]});
  if(p==="/modeling/model-specs/creation-context")return send({planId:PLAN,departmentCode:"PJM",writable:true});
  if(p==="/modeling/model-specs/access-capabilities")return send(Object.fromEntries(models.map(m=>[m.id,{canEdit:true,canManage:true,ownerId:"fixture",ownerName:"自动化测试",departmentCode:"PJM"}])));
  if(p==="/catalog/domains/tree")return send([{id:DOMAIN,code:"PJM",name:"项目管理域",lifecycleStatus:"ACTIVE",children:[]}]);
  if(p==="/catalog/domains")return send({content:[{id:DOMAIN,code:"PJM",name:"项目管理域",lifecycleStatus:"ACTIVE",children:[]}],totalElements:1});
  if(p==="/modeling/warehouse-plans")return send([{id:PLAN,name:"项目管理（自动化测试数据）",code:"PJM",ownerId:"fixture",tenantId:"default",departmentCode:"PJM"}]);
  if(p==="/modeling/warehouse-plans/"+PLAN)return send({id:PLAN,name:"项目管理（自动化测试数据）",code:"PJM",ownerId:"fixture",tenantId:"default",departmentCode:"PJM"});
  if(p.endsWith("/baseline/sources"))return send({bindings:[],totalPages:0});
  if(p==="/modeling/dimension-definitions")return send([]);
  if(p==="/modeling/model-specs")return send(models);
  if(p==="/modeling/model-specs/workbench"){
   const pageIndex=Number(u.searchParams.get("page")||0),size=Number(u.searchParams.get("size")||10);
   return send({content:models.slice(pageIndex*size,(pageIndex+1)*size).map(m=>({kind:"MODEL_SPEC",id:m.id,name:m.name,code:m.name,planId:PLAN,domainId:DOMAIN,objectType:m.modelType,layer:m.layer,status:m.status,revision:m.revision})),totalElements:models.length,totalPages:Math.ceil(models.length/size),number:pageIndex,size});
  }
  if(p==="/modeling/model-specs/workbench-summaries"){if(failSummary)return send(selected.map(m=>({...summary(m),readState:"FAILED",reasonCode:"MODEL_PROGRESS_READ_FAILED",progress:null})));return send(selected.map(summary));}
  if(p.endsWith("/release-candidates/progress"))return send({environment:"dev",summary:"自动化测试数据：表结构与接入结果分开保留",primary:{action:"BUILD",label:"开始构建",hint:"测试夹具",candidateId:null,candidateVersion:null},
    models:selected.map(m=>({modelSpecId:m.id,modelName:m.name,revision:1,structure:"READY",data:progress(m).state==="PROCESSING"?"TRIAL_RUNNING":"WAITING_DATA",waitingFor:m.layer==="ODS"?[]:[names[0]],candidateId:null,note:"",progress:progress(m)})),candidates:[]});
  if(p.endsWith("/checks"))return send({checksum:"check",checkedAt:"2026-11-11T00:00:00Z",canBuild:true,waitingForData:false,counts:{},models:selected.map(m=>({modelSpecId:m.id,modelName:m.name,revision:1,implementationRevision:1,targetTable:m.name,targetAction:"REUSE",issues:[]})),general:[],plan:{canStart:true,blockers:[],orderedEntries:[],odsPreparation:[],planChecksum:"fixture-396-plan"}});
  if(p.endsWith("/materialization-plan"))return send({canStart:true,blockers:[],orderedEntries:[],odsPreparation:[],planChecksum:"fixture-396-plan",strategy:"WITH_MISSING_UPSTREAMS"});
  if(p.includes("materialization")&&p.includes("status"))return send(models.map(m=>({modelSpecId:m.id,candidateId:m.id,candidateVersion:1,environment:"dev",candidateStatus:"BUILT",currentImplementationRevision:1,evidence:{modelSpecId:m.id,modelName:m.name,modelRevision:1,implementationRevision:1,targetRelation:"public."+m.name,runStatus:"BUILT",relationState:"VERIFIED",attempt:1,finishedAt:"2026-11-11T00:00:00Z",observedAt:"2026-11-11T00:00:00Z"}})));
  const direct=models.find(m=>p==="/modeling/model-specs/"+m.id);if(direct)return send(direct);
  if(p.endsWith("/delivery-status")||p.endsWith("/build-status")){
   const m=models.find(x=>p.includes(x.id))||models[0];
   return send({modelSpecId:m.id,modelRevision:1,modelChecksum:m.checksum,planId:PLAN,environment:"dev",candidate:null,observedAt:"2026-11-11T00:00:00Z",workspace:null,recommendedStep:"verification",wizard:["definition","implementation","verification"].map(key=>({key,canView:true,canEdit:true,reasonCode:null,primaryAction:null})),steps:[],actions:[]});
  }
  defaults.push(p);return send([]);
 });
 let result={browser:await browser.version(),fixture:true,artifactSourceRevision:process.env.SOURCE_REVISION||"3f8f1aea40d52dd70b0c547e6e736b1032fa3bac",artifactImageId:"sha256:154dd428c59be096522ff9a50278069c8eb06df55a18ae42ab4a20c5726c855a",checks:[],errors,defaults};
 try {
  await page.goto(base+"/#/data-modeling/dimensions/workbench",{waitUntil:"domcontentloaded",timeout:30000});
  await page.getByText("ods_budget_v2",{exact:true}).first().waitFor({timeout:30000});
  await page.getByText("字段超长，拒绝 1 行",{exact:true}).first().waitFor({timeout:30000});
  assert((await page.locator("body").innerText()).includes("当前状态"));
  assert((await page.locator("body").innerText()).includes("未就绪"));
  assert((await page.locator("body").innerText()).includes("已就绪"));
  assert((await page.locator("body").innerText()).includes("需处理"));
  const href=await page.locator('a[href="#/foundation/data-sources/access/48"]').first().getAttribute("href");
  assert.strictEqual(href,"#/foundation/data-sources/access/48");
  result.checks.push("list statuses, short reasons, published version and hash task link");
  await page.screenshot({path:path.join(out,"list-desktop.png"),fullPage:true});
  await page.locator(".ant-pagination-item-2").click();
  await page.getByText("biz_dwd_project_node_v2",{exact:true}).first().waitFor();
  await page.getByText("上游 ods_quality_issue_v2：字段超长，拒绝 1 行",{exact:true}).first().waitFor();
  assert((await page.locator("table").first().innerText()).includes("处理中"));
  assert((await page.locator("table").first().innerText()).includes("已就绪"));
  await page.screenshot({path:path.join(out,"downstream-desktop.png"),fullPage:true});
  result.checks.push("all four states and the exact failed/waiting upstream are visible");
  await page.locator(".ant-pagination-item-1").click();
  await page.getByText("ods_budget_v2",{exact:true}).first().waitFor();
  const select=page.locator('input[aria-label="选择当前页"]');await select.check();
  await page.getByRole("button",{name:/生成构建发布单/}).click();
  await page.getByRole("dialog").waitFor();
  await page.getByRole("dialog").getByText("字段超长，拒绝 1 行",{exact:true}).first().waitFor({timeout:30000});
  await page.screenshot({path:path.join(out,"bulk-desktop.png"),fullPage:true});
  assert((await page.getByRole("dialog").innerText()).includes("当前状态"));
  result.checks.push("bulk dialog uses the same state and reason");
  await page.setViewportSize({width:390,height:844});
  await page.screenshot({path:path.join(out,"bulk-narrow.png"),fullPage:true});
  result.narrowWidth=await page.evaluate(()=>document.documentElement.scrollWidth);
  result.narrowScroll=await page.getByRole("dialog").evaluate(el=>{const nodes=[...el.querySelectorAll("*")].filter(n=>n.scrollWidth>n.clientWidth+10 && /auto|scroll/.test(getComputedStyle(n).overflowX));return nodes.map(n=>{n.scrollLeft=n.scrollWidth;return {className:n.className,width:n.clientWidth,scrollWidth:n.scrollWidth};});});
  assert(result.narrowScroll.length>0,"wide table remains horizontally scrollable");
  await page.screenshot({path:path.join(out,"bulk-narrow-status.png"),fullPage:true});
  result.checks.push("narrow dialog rendered");
  await page.getByRole("dialog").getByRole("button",{name:"关闭",exact:true}).first().click();
  await page.getByRole("dialog").waitFor({state:"hidden"});
  await page.setViewportSize({width:1366,height:768});
  await page.goto(base+"/#/data-modeling/dimensions/workbench?modelSpecId="+models[2].id+"&step=verification",{waitUntil:"domcontentloaded"});
  await page.locator('section[aria-label="当前状态"]').getByText("字段超长，拒绝 1 行",{exact:true}).waitFor({timeout:10000});
  await page.screenshot({path:path.join(out,"detail-desktop.png"),fullPage:true});
  fs.writeFileSync(path.join(out,"detail-text.txt"),await page.locator("body").innerText());
  result.detailCard=await page.locator('section[aria-label="当前状态"]').count();
  assert(result.detailCard>0,"detail current-state card is mounted");
  if(result.detailCard)assert((await page.locator('section[aria-label="当前状态"]').innerText()).includes("需处理"));
  assert(!(await page.locator("body").innerText()).includes("应用发生未预期错误"));
  result.checks.push("active model detail uses the same state and short reason");
  await page.setViewportSize({width:390,height:844});
  await page.screenshot({path:path.join(out,"detail-narrow.png"),fullPage:true});
  const card=page.locator('section[aria-label="当前状态"]');
  const box=await card.boundingBox();assert(box && box.width>0);
  await page.setViewportSize({width:1366,height:768});
  failSummary=true;
  await page.goto(base+"/#/data-modeling/dimensions/workbench",{waitUntil:"domcontentloaded"});
  await page.getByText("状态读取失败，请刷新重试",{exact:true}).first().waitFor({timeout:15000});
  await page.screenshot({path:path.join(out,"list-read-failure.png"),fullPage:true});
  assert(!(await page.locator("table").first().innerText()).includes("已就绪"));
  result.checks.push("summary read failure clears green states");
  result.requests=requests;
  fs.writeFileSync(path.join(out,"browser-result.json"),JSON.stringify(result,null,2));
  assert.strictEqual(errors.length,0,JSON.stringify(errors));
  console.log(JSON.stringify({browser:result.browser,checks:result.checks,detailCard:result.detailCard,narrowWidth:result.narrowWidth,errors},null,2));
 } catch(e) {
  fs.writeFileSync(path.join(out,"browser-result.json"),JSON.stringify({...result,error:String(e),requests},null,2));
  await page.screenshot({path:path.join(out,"failure.png"),fullPage:true}).catch(()=>{});
  fs.writeFileSync(path.join(out,"failure-text.txt"),await page.locator("body").innerText().catch(error=>String(error)));
  fs.writeFileSync(path.join(out,"browser-result.json"),JSON.stringify({...result,error:String(e),requests},null,2));
  throw e;
 } finally {await browser.close();}
})().catch(e=>{console.error(e);process.exit(1);});
