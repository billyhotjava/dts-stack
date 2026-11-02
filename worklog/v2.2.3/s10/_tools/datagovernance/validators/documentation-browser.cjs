/* Browser client: reads the authoritative remote HTML over SSH and stores evidence remotely.
 * Run the source on a workstation with Chrome and playwright-core; source/build/checks remain on ARM64.
 * SSH TCP forwarding is not required. The preview serves exact remote bytes, with no local source checkout.
 */
"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const {execFileSync} = require("node:child_process");
const {chromium} = require(process.env.PLAYWRIGHT_MODULE || "playwright-core");
const host = process.env.DOCUMENTATION_SSH_HOST || "root@116.204.84.99";
const repo = process.env.DOCUMENTATION_SOURCE_REPO;
const output = process.env.DOCUMENTATION_EVIDENCE_DIR;
assert(repo && output, "Set the remote source and evidence directories explicitly.");
const quote = value => "'" + value.replaceAll("'", "'\\''") + "'";
const remoteBytes = new Map();
const read = name => {
  if (remoteBytes.has(name)) return remoteBytes.get(name);
  for (let attempt=0;attempt<2;attempt++) {
    try {
      const data=execFileSync("ssh", [host, "cat -- " + quote(name)], {maxBuffer:16*1024*1024,timeout:20000});
      remoteBytes.set(name,data);
      return data;
    } catch (error) {
      if (attempt===1) throw error;
    }
  }
};
const write = (name, data) => execFileSync("ssh", [host, "cat > " + quote(path.posix.join(output, name))], {input:data});
const prefix = "/worklog/v2.2.3/s10/datagovernance/";
const mime = {".html":"text/html; charset=utf-8",".css":"text/css; charset=utf-8",".js":"application/javascript; charset=utf-8",
  ".json":"application/json; charset=utf-8",".svg":"image/svg+xml",".png":"image/png",".jpg":"image/jpeg",".sql":"text/plain; charset=utf-8"};
const server = http.createServer((req,res)=>{
  try{
    const relative = decodeURIComponent(new URL(req.url,"http://localhost").pathname);
    if (relative==="/favicon.ico") {res.writeHead(204);res.end();return;}
    const name = path.posix.resolve(repo, "."+relative);
    if (!name.startsWith(repo+"/")) throw new Error("Path outside repository");
    const data = read(name);
    res.writeHead(200, {"content-type":mime[path.extname(name)]||"application/octet-stream","cache-control":"no-store"});
    res.end(data);
  }catch(error){res.writeHead(404);res.end("Resource unavailable");}
});
(async()=>{
  await new Promise(resolve=>server.listen(0,"127.0.0.1",resolve));
  const base = "http://127.0.0.1:"+server.address().port;
  const browser = await chromium.connectOverCDP(process.env.DOCUMENTATION_CDP_URL || "http://127.0.0.1:9228");
  const context = await browser.newContext({viewport:{width:1440,height:1000},acceptDownloads:true});
  const page = await context.newPage();
  const errors=[],failed=[],external=[];
  page.on("pageerror", e=>errors.push(e.message));
  page.on("response", r=>{if(r.status()>=400)failed.push([r.status(),r.url()]);});
  page.on("request", r=>{if(!r.url().startsWith(base)&&!r.url().startsWith("data:"))external.push(r.url());});
  const report = {browser:browser.version(),sourceRepository:repo,transport:"exact remote bytes over SSH; no copied local source",
    scope:"documentation browser acceptance; no deployed application or model release acceptance",viewports:[],departments:[],details:[]};
  try{
    await page.goto(base+prefix+"index.html");
    await page.getByRole("heading",{name:"从部门业务，找到治理资料"}).waitFor();
    assert.equal(await page.locator(".department-card").count(),4);
    assert.equal(await page.locator(".stats strong").allTextContents().then(v=>v.join(",")),"99,19,19,520");
    write("home-desktop.png",await page.screenshot({fullPage:true}));
    for(const [code,label] of [["pjm","项目管理"],["eqp","设备管理"],["finance","财务管理"],["patent","专利管理"]]){
      await page.locator(".department-card").filter({has:page.getByRole("heading",{name:label,exact:true})}).click();
      await page.getByRole("heading",{name:label,exact:true}).waitFor();
      assert.equal(await page.locator("section.module").count(),6);
      await page.locator(".sidebar details[open] .nav-items a").filter({hasText:"数据接入"}).click();
      assert.equal(new URL(page.url()).hash,"#ingestion");
      assert(await page.locator("#ingestion .resource").count()>1);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
      report.departments.push({code,modules:6,ingestionNavigation:"PASS"});
      if(code==="patent")write("patent-desktop.png",await page.screenshot({fullPage:true}));
      await page.locator(".brand").click();
    }
    const conversion=JSON.parse(read(repo+"/worklog/v2.2.3/s10/_tools/datagovernance/reports/html-documentation.json"));
    for(const item of conversion.documents){
      await page.goto(base+prefix+item.html);
      assert(await page.locator("article.document").isVisible(),item.html);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,item.html);
      report.details.push(item.html);
    }
    await page.goto(base+prefix+"departments/finance/index.html");
    const download=page.waitForEvent("download");
    await page.locator("#delivery .resource").filter({hasText:"下载正式模型包"}).click();
    const artifact=await download;
    assert(artifact.suggestedFilename().endsWith(".zip"));
    report.formalPackageDownload="PASS";
    for(const width of [1366,768,390]){
      await page.setViewportSize({width,height:900});
      await page.goto(base+prefix+"index.html");
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
      if(width<=760){
        await page.getByRole("button",{name:"菜单",exact:true}).click();
        assert.equal(await page.getByRole("button",{name:"菜单",exact:true}).getAttribute("aria-expanded"),"true");
      }
      await page.locator("#menu-filter").fill("不存在的业务");
      assert(await page.locator("#menu-empty").isVisible());
      await page.locator("#menu-filter").fill("财务");
      await page.locator("summary a").filter({hasText:"财务管理"}).click();
      await page.getByRole("heading",{name:"财务管理",exact:true}).waitFor();
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
      report.viewports.push({width,overflow:false,menuSearch:"PASS",departmentNavigation:"PASS"});
      if(width===390)write("finance-mobile.png",await page.screenshot({fullPage:true}));
    }
    report.narrowDocuments = [];
    for (const document of ["05-applications/eqp/index.html","02-ingestion/finance/index.html","03-modeling/pjm/dbt/index.html"]) {
      await page.goto(base+prefix+document);
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,document);
      report.narrowDocuments.push(document);
    }
    await page.goto(base+prefix+"01-planning/index.html");
    await page.getByRole("heading",{name:"数仓规划操作手册",exact:true}).waitFor();
    await page.setViewportSize({width:1366,height:900});
    write("planning-manual-desktop.png",await page.screenshot());
    for (const section of ["business-domains","processes","layers","marts","subjects"]) {
      await page.locator('.sidebar nav a[href="#'+section+'"]').click();
      assert.equal(new URL(page.url()).hash,"#"+section);
    }
    await page.locator('.sidebar nav a[href="#dictionary"]').click();
    await page.locator("#model-appendix > summary").click();
    assert.equal(await page.locator(".dictionary tbody tr").count(),128);
    assert.equal(await page.locator(".dictionary tbody tr:not([hidden])").count(),99);
    await page.locator("#package-filter").selectOption("patent");
    assert.equal(await page.locator(".dictionary tbody tr:not([hidden])").count(),6);
    await page.locator("#model-search").fill("biz_ads_patent_board");
    assert.equal(await page.locator(".dictionary tbody tr:not([hidden])").count(),1);
    await page.locator("#model-search").fill("unknown-patent-model");
    assert.equal(await page.locator(".dictionary tbody tr:not([hidden])").count(),0);
    await page.locator("#reset").click();
    assert.equal(await page.locator(".dictionary tbody tr:not([hidden])").count(),99);
    await page.locator("#model-appendix > summary").click();
    await page.emulateMedia({media:"print"});
    assert.equal(await page.locator(".sidebar").isVisible(),false);
    await page.emulateMedia({media:"screen"});
    await page.setViewportSize({width:390,height:900});
    await page.goto(base+prefix+"01-planning/index.html");
    write("planning-manual-mobile.png",await page.screenshot());
    report.manualMenusAndDictionary = "PASS";
    assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
    await page.getByRole("link",{name:"← 数据治理资料总览",exact:true}).click();
    await page.getByRole("heading",{name:"从部门业务，找到治理资料"}).waitFor();
    report.planningRoundtrip = "PASS";
    report.referencePages = [];
    for (const entry of conversion.referencePages || []) {
      await page.setViewportSize({width:1366,height:900});
      await page.goto(base+prefix+"01-planning/index.html");
      await page.locator(".appendix-submenu a").filter({hasText:entry.title}).click();
      await page.getByRole("heading",{name:entry.title,exact:true}).waitFor();
      assert(new URL(page.url()).pathname.endsWith(entry.html));
      assert.equal(await page.locator('a[href$=".json"]:not([download])').count(),0);
      const expected = {
        businessCategories:entry.recordCounts.businessCategories, dataDomains:entry.recordCounts.dataDomains,
        domainPackages:entry.recordCounts.domainPackages, processes:entry.recordCounts.processes,
        layers:entry.recordCounts.layers, marts:entry.recordCounts.marts, subjects:entry.recordCounts.subjects,
        contentFiles:entry.html.endsWith("/content-index.html") ? entry.recordCounts.registeredFiles : undefined,
        deliveryFiles:entry.html.endsWith("/delivery-manifest.html") ? entry.recordCounts.registeredFiles : undefined
      };
      for (const [kind,count] of Object.entries(expected)) {
        if (count!==undefined) assert.equal(await page.locator('table[data-kind="'+kind+'"] tbody > tr').count(),count,kind);
      }
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false);
      if (entry.title==="业务过程") write("reference-processes-desktop.png",await page.screenshot());
      if (entry.title==="数据集市") {
        await page.getByRole("link",{name:"8 个主题",exact:true}).click();
        assert.equal(new URL(page.url()).hash,"#mart-PJM_MART");
      }
      await page.goto(base+prefix+entry.html);
      await page.setViewportSize({width:390,height:900});
      assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth),false,entry.title);
      if (entry.title==="业务分类与数据域") write("reference-domains-mobile.png",await page.screenshot());
      await page.emulateMedia({media:"print"});
      assert.equal(await page.locator(".sidebar").isVisible(),false);
      await page.emulateMedia({media:"screen"});
      report.referencePages.push({title:entry.title,records:"PASS",desktop:true,mobile:true,print:true});
    }
    await page.goto(base+prefix+"01-planning/index.html");
    assert.equal(await page.locator('a[href$=".json"]:not([download])').count(),0);
    await page.goto(base+prefix+"05-applications/eqp/index.html");
    await page.emulateMedia({media:"print"});
    assert.equal(await page.locator(".sidebar").isVisible(),false);
    assert(await page.locator("article.document").isVisible());
    report.printLayout="PASS";
    report.scriptErrors=errors;report.failedResponses=failed;report.externalRequests=external;
    assert.deepEqual(errors,[]);assert.deepEqual(failed,[]);assert.deepEqual(external,[]);
    report.status="PASS";
    write("browser-acceptance.json",JSON.stringify(report,null,2)+"\n");
    process.stdout.write(JSON.stringify({status:report.status,browser:report.browser,documents:report.details.length,
      departments:report.departments.length,viewports:report.viewports})+"\n");
  }finally{
    await context.close();await browser.close();await new Promise(resolve=>server.close(resolve));
  }
})().catch(error=>{process.stderr.write(error.stack+"\n");server.close();process.exitCode=1;});
