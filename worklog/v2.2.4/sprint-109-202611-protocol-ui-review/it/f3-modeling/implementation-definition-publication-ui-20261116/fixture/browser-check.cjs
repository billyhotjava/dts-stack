const assert=require("assert/strict"),fs=require("fs");
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||"/home/devops/.npm/_npx/e41f203b7505f1fb/node_modules/playwright");
(async()=>{
 const out=process.env.DTS_REVIEW_EVIDENCE||"/tmp/f3-definition-publication-browser-current";fs.mkdirSync(out,{recursive:true});
 const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||"/usr/bin/google-chrome",headless:true});
 const page=await browser.newPage({viewport:{width:1366,height:768}});
 const errors=[],consoleErrors=[],networkErrors=[],expected=[],requests=[],checks=[];
 page.on("pageerror",e=>errors.push(e.message));
 page.on("console",m=>{if(m.type()==="error"&&!/500|503|409|403/.test(m.text()))consoleErrors.push(m.text());});
 page.on("requestfailed",r=>networkErrors.push(r.url()));
 page.on("response",r=>{if(r.status()>=400&&!expected.some(x=>x.url===r.url()&&x.status===r.status()))networkErrors.push(r.status()+" "+r.url());});
 const now="2026-11-16T00:00:00Z",ref=n=>({modelSpecId:"model-a",revision:n,checksum:String(n).repeat(64)});
 const pub=n=>({id:"pub-"+n,model:ref(n),actorId:"maintainer",comment:"业务口径、关联字段及发布说明。".repeat(8),publishedAt:now});
 const initial=()=>({schemaVersion:1,owner:"MODELING_DEFINITION",modelSpecId:"model-a",state:"PUBLISHED",savedDefinition:ref(4),lastEventId:"event-3",currentPublication:pub(3),canPublish:true,canWithdraw:true,observedAt:now});
 let fact=initial(),mode="normal",posted=new Map(),withdrawn=new Set(),failOnce=false,legacyFail=false;
 const reset=()=>{fact=initial();mode="normal";posted=new Map();withdrawn=new Set();failOnce=false;legacyFail=false;};
 await page.route("**/api/modeling/model-specs/*/**",async route=>{
  const q=route.request(),u=new URL(q.url()),method=q.method(),body=method==="POST"?q.postDataJSON():null;
  requests.push({path:u.pathname,method,params:Object.fromEntries(u.searchParams),body});
  const send=async(status,data)=>{if(status>=400)expected.push({status,url:q.url()});await route.fulfill({status,contentType:"application/json",body:JSON.stringify(data)});};
  const row=n=>({publication:pub(n),withdrawn:withdrawn.has("pub-"+n),withdrawnAt:withdrawn.has("pub-"+n)?now:null,canWithdraw:!withdrawn.has("pub-"+n)});
  if(u.pathname.endsWith("/definition-publication"))return send(200,fact);
  if(u.pathname.endsWith("/definition-rules"))return send(200,{scope:"DEFINITION_RULES",rules:{revision:fact.savedDefinition.revision,checksum:fact.savedDefinition.checksum,status:"READY",blockers:[]}});
  if(u.pathname.endsWith("/definition-publications")&&method==="GET"){
   const cursor=u.searchParams.get("beforePublicationId");
   return send(200,{modelSpecId:"model-a",content:cursor==="pub-2"?[]:cursor==="pub-1"?[row(1)]:[...(fact.currentPublication?.model.revision===4?[row(4)]:[]),row(3),row(2)],nextBeforePublicationId:cursor==="pub-1"?null:cursor==="pub-2"?"pub-1":"pub-2",observedAt:now});
  }
  if(u.pathname.endsWith("/lifecycle"))return legacyFail?send(503,{message:"旧生命周期记录暂不可用"}):send(200,{events:[],artifacts:[]});
  if(u.pathname.endsWith("/revisions"))return send(200,{currentRevision:4,nextBeforeRevision:null,content:[4,3].map(revision=>({revision,checksum:String(revision).repeat(64),status:"DRAFT",savedAt:now}))});
  if(method==="POST"){
   if(mode==="conflict"&&!failOnce){failOnce=true;fact.savedDefinition=ref(5);fact.lastEventId="concurrent-event";return send(409,{message:"设计修订已变化，请重新读取"});}
   const previous=posted.get(body.idempotencyKey);
   if(previous)return send(200,{command:previous,currentFact:fact,replayed:true});
   let command;
   if(u.pathname.endsWith("/withdraw")){
    const id=u.pathname.split("/").at(-2),n=Number(id.split("-").at(-1));withdrawn.add(id);
    if(fact.currentPublication?.id===id){fact.currentPublication=null;fact.state="WITHDRAWN";fact.canWithdraw=false;}
    fact.lastEventId="withdraw-"+id;
    command={id:fact.lastEventId,action:"WITHDRAW",publicationId:id,definition:ref(n),headAfterId:fact.currentPublication?.id||null,actorId:"maintainer",comment:body.comment,createdAt:now};
   }else{
    fact.currentPublication={...pub(body.revision),comment:body.comment};fact.state="PUBLISHED";fact.lastEventId="event-"+body.revision;fact.canPublish=false;fact.canWithdraw=true;
    command={id:fact.lastEventId,action:"PUBLISH",publicationId:fact.currentPublication.id,definition:ref(body.revision),headAfterId:fact.currentPublication.id,actorId:"maintainer",comment:body.comment,createdAt:now};
   }
   posted.set(body.idempotencyKey,command);
   if(mode==="uncertain"&&!failOnce){failOnce=true;return send(500,{message:"请求结果未知"});}
   return send(200,{command,currentFact:fact,replayed:false});
  }
  networkErrors.push("unhandled "+method+" "+u.pathname);return send(404,{message:"fixture route missing"});
 });
 const section=()=>page.locator('section[aria-label="定义发布"]');
 const open=async(query="")=>{await page.goto("http://127.0.0.1:18991/"+query);await section().getByText("已保存设计：",{exact:true}).waitFor();};
 try{
  await open();
  assert.equal(requests.some(x=>x.path.endsWith("/lifecycle")||x.path.endsWith("/revisions")||x.path.endsWith("/definition-rules")||x.method==="POST"),false);
  const frame=await page.getByRole("dialog").evaluate(e=>({backdrop:getComputedStyle(e.parentElement).position,display:getComputedStyle(e).display,width:e.getBoundingClientRect().width}));
  assert.equal(frame.backdrop,"fixed");assert.equal(frame.display,"flex");
  await section().getByRole("button",{name:"检查定义规则",exact:true}).click();await section().getByText(/定义规则检查通过/).waitFor();
  await section().getByRole("button",{name:"r2 · 查看设计",exact:true}).click();assert.equal(await page.locator('[aria-label="打开的设计版本"]').textContent(),"已打开 r2");
  await page.screenshot({path:out+"/desktop.png"});
  await page.setViewportSize({width:390,height:844});
  await section().getByRole("button",{name:"撤回 r2",exact:true}).scrollIntoViewIfNeeded();
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true);
  const modalBody=await page.locator(".dmx-modal__body").evaluate(e=>({height:e.clientHeight,scrollHeight:e.scrollHeight,overflow:getComputedStyle(e).overflowY}));
  assert.equal(modalBody.scrollHeight>modalBody.height,true);assert.equal(modalBody.overflow,"auto");
  const footer=await page.locator(".dmx-modal__footer").boundingBox();assert.equal(footer.y+footer.height<=844+1,true);
  const scrollable=await section().evaluate(root=>{const e=Array.from(root.querySelectorAll("*")).find(e=>e.scrollWidth>e.clientWidth+8&&["auto","scroll"].includes(getComputedStyle(e).overflowX));if(!e)return false;e.scrollLeft=e.scrollWidth;return e.scrollLeft>0;});
  assert.equal(scrollable,true);await page.screenshot({path:out+"/mobile-scrolled.png"});
  await section().getByRole("button",{name:"查看更早发布记录",exact:true}).click();await section().getByText("本批暂无可查看的定义发布记录",{exact:true}).waitFor();
  await section().getByRole("button",{name:"查看更早发布记录",exact:true}).click();await section().getByRole("button",{name:"r1 · 查看设计",exact:true}).waitFor();
  checks.push("independent GETs; explicit matching rules; exact revision callback; bounded cursor advances empty authorized batch; real modal/table styles at 1366 and 390");
  reset();mode="uncertain";await page.setViewportSize({width:1366,height:768});await open();
  await section().getByLabel("定义发布操作说明").fill("确认金额与期次口径");
  await section().getByRole("button",{name:"发布已保存设计 r4",exact:true}).click();await section().getByText("定义操作结果待确认",{exact:true}).waitFor();
  fact.savedDefinition=ref(5);await section().getByRole("button",{name:"重新读取状态",exact:true}).click();await section().getByRole("button",{name:"发布已保存设计 r5",exact:true}).waitFor();
  await section().getByRole("button",{name:"重试原定义请求",exact:true}).click();await section().getByText("原发布请求已确认，当前状态以上方事实为准。",{exact:true}).waitFor();
  let posts=requests.filter(x=>x.method==="POST");assert.deepEqual(posts.at(-1).body,posts.at(-2).body);assert.equal(posts.at(-1).body.revision,4);assert.equal(posts.at(-1).body.checksum,"4".repeat(64));assert.equal(posts.at(-1).body.comment,"确认金额与期次口径");
  await section().getByRole("button",{name:"撤回 r4",exact:true}).click();await section().getByText("已撤回设计 r4 的发布记录。",{exact:true}).waitFor();
  await section().getByText("选中版本已撤回",{exact:false}).waitFor();
  await section().getByRole("button",{name:"撤回 r2",exact:true}).click();await section().getByText("已撤回设计 r2 的发布记录。",{exact:true}).waitFor();assert.equal(fact.currentPublication,null);
  checks.push("POST exact saved revision/checksum/expected event/comment; uncertain 500 retains original key/body after saved revision changes; head withdrawal never falls back; older publication withdraws with null head");
  reset();mode="conflict";await open();await section().getByLabel("定义发布操作说明").fill("保留冲突前说明");
  await section().getByRole("button",{name:"发布已保存设计 r4",exact:true}).click();await section().getByText("定义操作未提交",{exact:true}).waitFor();
  await section().getByRole("button",{name:"发布已保存设计 r5",exact:true}).waitFor();assert.equal(await section().getByLabel("定义发布操作说明").inputValue(),"保留冲突前说明");
  posts=requests.filter(x=>x.method==="POST");const conflicting=posts.at(-1).body;
  await section().getByRole("button",{name:"发布已保存设计 r5",exact:true}).click();await section().getByText("已发布设计 r5。",{exact:true}).waitFor();
  posts=requests.filter(x=>x.method==="POST");assert.notEqual(posts.at(-1).body.idempotencyKey,conflicting.idempotencyKey);assert.equal(posts.at(-1).body.revision,5);assert.equal(posts.at(-1).body.expectedEventId,"concurrent-event");
  checks.push("409 preserves comment, refreshes exact saved pins and requires explicit new command");
  reset();await open("?readonly=1");assert.equal(await section().getByRole("button",{name:"发布已保存设计 r4",exact:true}).isDisabled(),true);assert.equal(await section().getByRole("button",{name:"撤回 r2",exact:true}).isDisabled(),true);await page.screenshot({path:out+"/historical-readonly.png"});
  reset();legacyFail=true;await open("?versions=1");await page.getByText("模型附加信息读取失败。",{exact:true}).waitFor();await page.getByRole("heading",{name:"已保存的设计版本",exact:true}).waitFor();assert.equal(await section().getByRole("button",{name:"发布已保存设计 r4",exact:true}).isEnabled(),true);
  await page.locator(".dmx-modal__footer").getByRole("button",{name:/^关\s*闭$/}).click();await page.getByText("弹窗已关闭",{exact:true}).waitFor();
  checks.push("historical readonly overrides server mutation caps; original versions/history preserved despite lifecycle 503; close remains reachable");
  assert.deepEqual(errors,[]);assert.deepEqual(consoleErrors,[]);assert.deepEqual(networkErrors,[]);
  fs.writeFileSync(out+"/result.json",JSON.stringify({result:"PASS",browser:browser.version(),scope:"actual production dialog, definition panel/API methods, history and CompactTable; fixture endpoints only, build/release dependency unrendered stub; authenticated product page NOT_RUN",frame,modalBody,checks,errors,console_errors:consoleErrors,unexpected_network:networkErrors,expected_fixture_failures:expected,requests},null,2));console.log("PASS",browser.version());
 }catch(e){console.error("DEBUG",JSON.stringify({errors,consoleErrors,networkErrors,requests}),await page.locator("body").innerText());await page.screenshot({path:out+"/failure.png"});throw e;}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exit(1)});
