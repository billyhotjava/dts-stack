const assert=require('assert/strict'),fs=require('fs');
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'/home/devops/.npm/_npx/e41f203b7505f1fb/node_modules/playwright');
(async()=>{
 const out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/f3-version-history-browser-current';fs.mkdirSync(out,{recursive:true});
 const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true});
 const page=await browser.newPage({viewport:{width:1366,height:768}});const errors=[],consoleErrors=[],requests=[],networkErrors=[],expected=[];
 page.on('pageerror',e=>errors.push(e.message));page.on('console',m=>{if(m.type()==='error'&&!m.text().includes('503'))consoleErrors.push(m.text());});
 page.on('requestfailed',r=>networkErrors.push(r.url()));page.on('response',r=>{if(r.status()>=400){if(r.url().includes('/model-error/revisions')&&r.status()===503)expected.push(r.status()+' '+r.url());else networkErrors.push(r.status()+' '+r.url());}});
 await page.route('**/api/modeling/model-specs/*/revisions?*',async route=>{
  const url=new URL(route.request().url());requests.push({url:url.pathname,before:url.searchParams.get('beforeRevision'),limit:url.searchParams.get('limit')});
  if(url.pathname.includes('model-error')){await route.fulfill({status:503,contentType:'application/json',body:JSON.stringify({message:'设计历史暂不可用',code:'HISTORY_UNAVAILABLE'})});return;}
  const revisions=url.searchParams.get('beforeRevision')==='2'?[1]:[3,2];
  await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify({currentRevision:3,nextBeforeRevision:revisions[0]===3?2:null,content:revisions.map(revision=>({revision,checksum:String(revision).repeat(64),status:'DRAFT',savedAt:'2026-11-15T00:00:00Z'}))})});
 });
 try {
  await page.goto('http://127.0.0.1:18988');await page.getByRole('button',{name:'r3 · 查看设计',exact:true}).waitFor();
  await page.getByRole('button',{name:'r2 · 查看设计',exact:true}).click();assert.equal(await page.locator('output').textContent(),'已打开 r2');
  await page.getByRole('button',{name:'查看更早版本',exact:true}).click();await page.getByRole('button',{name:'r1 · 查看设计',exact:true}).waitFor();assert.equal(requests[requests.length-1].before,'2');assert.equal(requests[requests.length-1].limit,'20');
  await page.getByRole('button',{name:'返回最新版本',exact:true}).click();await page.getByRole('button',{name:'r3 · 查看设计',exact:true}).waitFor();
  await page.screenshot({path:out+'/desktop.png',fullPage:true});
  await page.setViewportSize({width:390,height:844});await page.waitForTimeout(150);assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true,'mobile page overflow');await page.screenshot({path:out+'/mobile.png',fullPage:true});const scrolled=await page.evaluate(()=>{const e=Array.from(document.querySelectorAll('*')).find(e=>e.scrollWidth>e.clientWidth+8&&['auto','scroll'].includes(getComputedStyle(e).overflowX));if(!e)return false;e.scrollLeft=e.scrollWidth;return e.scrollLeft>0;});assert.equal(scrolled,true,'table columns must remain reachable by horizontal scrolling');await page.screenshot({path:out+'/mobile-scrolled.png',fullPage:true});
  await page.locator('#error').click();await page.getByText('设计版本读取失败',{exact:true}).waitFor();assert.equal(await page.getByText('本页暂无可显示的设计版本',{exact:true}).count(),0);await page.getByRole('button',{name:'重新加载',exact:true}).click();await page.getByText('设计版本读取失败',{exact:true}).waitFor();
  await page.locator('#normal').click();await page.getByRole('button',{name:'r3 · 查看设计',exact:true}).waitFor();
  assert.deepEqual(errors,[]);assert.deepEqual(consoleErrors,[]);assert.deepEqual(networkErrors,[]);assert.equal(expected.length,2);
  fs.writeFileSync(out+'/result.json',JSON.stringify({result:'PASS',browser:browser.version(),scope:'actual production history component, API helper and CompactTable; isolated API fixture, authenticated full product NOT_RUN',checks:['design list without build events','view revision callback','exact cursor and bounded page size','return to latest revision','1366x768 and 390x844 no page overflow; remaining table columns reachable by horizontal scroll','503 is explicit failure rather than empty history','retry and model switch recovery','no unexpected browser or network errors'],errors,console_errors:consoleErrors,unexpected_network:networkErrors,expected_fixture_failures:expected,requests},null,2));console.log('PASS',browser.version());
 }finally{await browser.close();}
})();
