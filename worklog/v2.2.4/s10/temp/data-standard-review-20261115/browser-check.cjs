const assert=require('assert/strict'),fs=require('fs');
const {chromium}=require(process.env.DTS_REVIEW_PLAYWRIGHT||'/home/devops/.npm/_npx/e41f203b7505f1fb/node_modules/playwright');
(async()=>{
 const out=process.env.DTS_REVIEW_EVIDENCE||'/tmp/dts-standards-chrome-current';fs.mkdirSync(out,{recursive:true});
 const browser=await chromium.launch({executablePath:process.env.DTS_REVIEW_CHROME||'/usr/bin/google-chrome',headless:true,args:['--no-proxy-server']});
 const page=await browser.newPage({viewport:{width:1366,height:768}}),errors=[],networkErrors=[],consoleErrors=[];
 page.on('pageerror',e=>errors.push(e.message));page.on('console',m=>{if(m.type()==='error')consoleErrors.push(m.text())});page.on('requestfailed',r=>networkErrors.push(r.url()));page.on('response',r=>{if(r.status()>=400)networkErrors.push(r.status()+' '+r.url())});
 try{
  await page.goto('http://127.0.0.1:18936/');await page.getByText('项目管理数据标准',{exact:true}).waitFor();
  await page.getByRole('button',{name:'文件管理',exact:true}).click();await page.getByText('标准说明.pdf',{exact:true}).waitFor();
  const version=page.getByLabel('文件版本',{exact:true});await version.fill('v2');
  await page.getByLabel('选择标准文件',{exact:true}).setInputFiles({name:'新增标准.pdf',mimeType:'application/pdf',buffer:Buffer.from('%PDF-1.7\nreview')});
  await page.getByRole('button',{name:'上传文件',exact:true}).click();await page.getByText('新增标准.pdf',{exact:true}).waitFor();
  assert.equal(await page.locator('.ant-table-row').filter({hasText:'新增标准.pdf'}).getByText('v2',{exact:true}).count(),1);
  assert.equal(await page.getByText('标准说明.pdf',{exact:true}).count(),1);
  const download=page.waitForEvent('download');await page.locator('.ant-table-row').filter({hasText:'新增标准.pdf'}).getByRole('button',{name:/下\s*载/}).click();assert.equal((await download).suggestedFilename(),'新增标准.pdf');
  await page.screenshot({path:out+'/desktop.png',animations:'disabled'});
  await page.setViewportSize({width:390,height:844});await page.waitForTimeout(200);
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true);
  await page.screenshot({path:out+'/mobile.png',animations:'disabled'});
  await page.locator('.ant-table-row').filter({hasText:'新增标准.pdf'}).getByRole('button',{name:/删\s*除/}).click();await page.getByRole('button',{name:/取\s*消/}).click();assert.equal(await page.getByText('新增标准.pdf',{exact:true}).count(),1);
  await page.getByRole('dialog',{name:'删除标准文件？'}).waitFor({state:'hidden'});await page.locator('.ant-drawer-close').click();await page.locator('#readonly').click();assert.equal(await page.getByRole('button',{name:'新建分组',exact:true}).isDisabled(),true);
  await page.getByRole('button',{name:'文件管理',exact:true}).click();await page.getByText('标准说明.pdf',{exact:true}).waitFor();assert.equal(await page.locator('input[type=file]').count(),0);assert.equal(await page.getByRole('button',{name:/删\s*除/}).count(),0);
  assert.deepEqual(errors,[]);assert.deepEqual(consoleErrors,[]);assert.deepEqual(networkErrors,[]);
  const result={result:'PASS',browser:browser.version(),checks:['actual production file-management components','open standard group','upload explicit v2','retain v1 history','download filename','cancel deletion retains file','read-only blocks writes','1366x768 and 390x844 without page overflow','no page/console/network errors'],errors,consoleErrors,networkErrors,scope:'isolated fixed-data component harness; authenticated product page and real HTTP storage NOT_RUN'};
  fs.writeFileSync(out+'/result.json',JSON.stringify(result,null,2));console.log(JSON.stringify(result));
 }finally{await browser.close();}
})();
