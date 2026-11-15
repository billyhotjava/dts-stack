const assert=require('assert/strict'),fs=require('fs');
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'/home/devops/.npm/_npx/e41f203b7505f1fb/node_modules/playwright');
(async()=>{
 const out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/f3-version-comparison-browser-current';fs.mkdirSync(out,{recursive:true});
 const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true});
 const page=await browser.newPage({viewport:{width:1366,height:768}});const errors=[],consoleErrors=[],networkErrors=[],expected=[],requests=[];let denyNext=false;
 page.on('pageerror',e=>errors.push(e.message));page.on('console',m=>{if(m.type()==='error'&&!/404|403/.test(m.text()))consoleErrors.push(m.text());});
 page.on('requestfailed',r=>networkErrors.push(r.url()));page.on('response',r=>{if(r.status()>=400){if(r.url().includes('/revision-comparison')&&[403,404].includes(r.status()))expected.push(r.status()+' '+r.url());else networkErrors.push(r.status()+' '+r.url());}});
 const change=(path,beforeValue,afterValue,attention=[])=>({path,section:path.startsWith('/fields')?'FIELDS':'DESIGN',kind:afterValue===null?'REMOVED':'MODIFIED',beforeValue,afterValue,attention});
 const all=Array.from({length:20},(_,i)=>change('/fields/label_'+i+'/displayName','原名称'+i,'新名称'+i));
 all.push(change('/fields/amount/dataType','text','numeric(18,2)',[{scope:'STRUCTURE',code:'FIELD_TYPE_CHANGED',message:'字段类型变化，部署前需核对类型转换与存量数据'}]));
 all.push(change('/fields/customer_name/nullable',true,false,[{scope:'STRUCTURE',code:'NULLABILITY_TIGHTENED',message:'字段改为非空，需先核对存量空值与填充策略'}]));
 all.push(change('/fields/phone/securityLevel','L2','L3',[{scope:'SECURITY',code:'SECURITY_LEVEL_CHANGED',message:'字段密级变化，需核对来源继承与访问范围'}]));
 all.push(change('/fields/obsolete',{name:'obsolete',dataType:'text',nullable:true},null,[{scope:'STRUCTURE',code:'FIELD_REMOVED',message:'移除字段需确认存量结构迁移和下游影响'}]));
 all.push(change('/description','旧说明','新说明'));
 await page.route('**/api/modeling/model-specs/*/**',async route=>{
  const u=new URL(route.request().url());requests.push({path:u.pathname,method:route.request().method(),params:Object.fromEntries(u.searchParams)});
  let body;
  if(u.pathname.endsWith('/lifecycle'))body={events:[],artifacts:[]};
  else if(u.pathname.endsWith('/revisions')){const rev=u.searchParams.get('beforeRevision')==='2'?[1]:[3,2];body={currentRevision:3,nextBeforeRevision:rev[0]===3?2:null,content:rev.map(revision=>({revision,checksum:String(revision).repeat(64),status:'DRAFT',savedAt:'2026-11-15T00:00:00Z'}))};}
  else if(u.pathname.endsWith('/revision-comparison')){
   const from=Number(u.searchParams.get('fromRevision')),to=Number(u.searchParams.get('toRevision')),offset=Number(u.searchParams.get('offset'));
   if(from===99||denyNext&&offset===20){const status=from===99?404:403;denyNext=false;await route.fulfill({status,contentType:'application/json',body:JSON.stringify({code:'MODEL_SPEC_NOT_FOUND',message:'该修订不可读取'})});return;}
   const rows=from===to?[]:all;
   body={modelSpecId:'model-a',scope:'DESIGN_DEFINITION',fromVersion:{revision:from,checksum:String(from).repeat(64)},toVersion:{revision:to,checksum:String(to).repeat(64)},differences:{totalChanges:rows.length,totalAttentionChanges:rows.length?4:0,structureReviewRequired:rows.length>0,offset,limit:20,nextOffset:offset+20<rows.length?offset+20:null,content:rows.slice(offset,offset+20)}};
  }else {await route.continue();return;}
  await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(body)});
 });
 try{
  await page.goto('http://127.0.0.1:18989');await page.getByRole('dialog').waitFor();await page.getByRole('button',{name:'r3 · 查看设计',exact:true}).waitFor();const frame=await page.getByRole('dialog').evaluate(e=>({backdrop:getComputedStyle(e.parentElement).position,display:getComputedStyle(e).display,width:e.getBoundingClientRect().width}));assert.equal(frame.backdrop,'fixed');assert.equal(frame.display,'flex');assert.equal(frame.width<=1366-16,true);await page.screenshot({path:out+'/dialog-top.png'});
  await page.getByRole('button',{name:'r2 · 查看设计',exact:true}).click();assert.equal(await page.locator('output').textContent(),'已打开 r2');
  const section=page.locator('[aria-label="设计修订比较"]');await section.locator('input[aria-label="基准修订"]').fill('1');await section.getByRole('button',{name:'比较设计',exact:true}).click();
  await section.getByText(/共 25 项设计差异，4 项需关注/).waitFor();assert.equal(requests.filter(x=>x.path.endsWith('/revision-comparison'))[0].params.limit,'20');
  await section.getByText('结构相关变化需先核对部署计划。',{exact:true}).waitFor();
  await section.getByRole('button',{name:'下一批差异',exact:true}).click();await section.getByText('字段类型变化，部署前需核对类型转换与存量数据',{exact:true}).waitFor();
  assert.equal(requests.filter(x=>x.path.endsWith('/revision-comparison')).at(-1).params.offset,'20');
  await section.getByText('查看完整定义',{exact:true}).click();await section.getByText('字段类型变化，部署前需核对类型转换与存量数据',{exact:true}).scrollIntoViewIfNeeded();
  const modalBody=await page.locator('.dmx-modal__body').evaluate(e=>({height:e.clientHeight,scrollHeight:e.scrollHeight,overflow:getComputedStyle(e).overflowY}));assert.equal(modalBody.scrollHeight>modalBody.height,true);assert.equal(modalBody.overflow,'auto');const footer=await page.locator('.dmx-modal__footer').boundingBox();assert.equal(footer.y+footer.height<=768+1,true);await page.screenshot({path:out+'/desktop.png'});
  await page.setViewportSize({width:390,height:844});await section.getByRole('button',{name:'返回首批差异',exact:true}).scrollIntoViewIfNeeded();assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true,'mobile page overflow');
  await page.screenshot({path:out+'/mobile.png'});
  const scrollable=await section.evaluate(root=>{const e=Array.from(root.querySelectorAll('*')).find(e=>e.scrollWidth>e.clientWidth+8&&['auto','scroll'].includes(getComputedStyle(e).overflowX));if(!e)return false;e.scrollLeft=e.scrollWidth;return e.scrollLeft>0;});assert.equal(scrollable,true);await page.screenshot({path:out+'/mobile-scrolled.png'});
  await section.getByRole('button',{name:'返回首批差异',exact:true}).click();await section.getByRole('button',{name:'下一批差异',exact:true}).waitFor();denyNext=true;await section.getByRole('button',{name:'下一批差异',exact:true}).click();await section.getByText(/当前账号无权访问/).waitFor();assert.equal(await section.getByText(/原名称/).count(),0);
  await section.locator('input[aria-label="基准修订"]').fill('99');await section.getByRole('button',{name:'比较设计',exact:true}).click();await section.getByText('指定设计修订不存在或不可访问，请核对修订号。',{exact:true}).waitFor();assert.equal(await section.getByText('两个设计修订的定义内容一致',{exact:true}).count(),0);
  await section.locator('input[aria-label="基准修订"]').fill('1');await section.locator('input[aria-label="对比修订"]').fill('1');await section.getByRole('button',{name:'比较设计',exact:true}).click();await section.getByText('两个设计修订的定义内容一致',{exact:true}).waitFor();
  assert.deepEqual(errors,[]);assert.deepEqual(consoleErrors,[]);assert.deepEqual(networkErrors,[]);assert.equal(expected.length,2);assert.equal(requests.every(x=>x.method==='GET'),true);
  fs.writeFileSync(out+'/result.json',JSON.stringify({result:'PASS',browser:browser.version(),scope:'actual production versions dialog, history, comparison and CompactTable; isolated API fixtures and unrendered build/release dependency stub, authenticated product page NOT_RUN',frame,modalBody,checks:['original design list and view callback preserved','explicit design revision comparison','global attention totals beyond first page','next offset from server','full field definition expansion','actual page base CSS/theme root, fixed modal frame and visible footer','1366x768 and 390x844, modal body scrolling and table horizontal scrolling','403 hides old comparison','404 never becomes no differences','same-definition result only after successful read','GET requests only, no unexpected errors'],errors,console_errors:consoleErrors,unexpected_network:networkErrors,expected_fixture_failures:expected,requests},null,2));console.log('PASS',browser.version());
 }finally{await browser.close();}
})();
