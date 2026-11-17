import {readFileSync} from "node:fs";
import {test,expect} from "@playwright/test";

type MenuNode={key:string;path:string;titleKey:string;title:string;icon?:string;externalLink?:string;children?:MenuNode[]};
const seed=JSON.parse(readFileSync(new URL("../../dts-admin/src/main/resources/config/data/portal-menu-seed.json",import.meta.url),"utf8"));
const plan="20000000-0000-0000-0000-000000000001",domain="30000000-0000-0000-0000-000000000001";
function menus(){
    let id=1;
    function node(n:MenuNode,sectionKey:string,parent=""):Record<string,unknown>{
        const path=n.externalLink||`${parent}/${n.path}`.replace(/\/{2,}/g,"/");
        return {id:id++,name:n.titleKey,displayName:n.title,path,icon:n.icon,deleted:false,
            metadata:JSON.stringify({key:n.key,sectionKey,entryKey:n.key,titleKey:n.titleKey,title:n.title,icon:n.icon}),
            children:(n.children||[]).map(child=>node(child,sectionKey,path))};
    }
    return (seed.portalNavSections as MenuNode[]).map(n=>node(n,n.key));
}
for(const width of [1366,390]){
    test(`department dimension form is independent of shared definitions at ${width}px`,async({page},info)=>{
        await page.setViewportSize({width,height:900});
        await page.addInitScript(()=>{
            const now=Date.now();
            localStorage.setItem("dts.platform.userStore",JSON.stringify({state:{
                userInfo:{id:"t06-author",username:"t06-author",fullName:"部门建模验证",roles:["ROLE_OP_ADMIN"],permissions:["modeling.manage"],enabled:true},
                userToken:{accessToken:"local-mock-only",authenticated:true,tokenExpiresAt:now+3600000}},version:0}));
            localStorage.setItem("dts.platform.session.loginTs",String(now));
            localStorage.setItem("dts.platform.session.lastActivity",String(now));
        });
        const errors:string[]=[],sharedRequests:string[]=[],writes:string[]=[];
        page.on("pageerror",e=>errors.push(e.message));
        await page.route(url=>url.pathname.startsWith("/api/"),async route=>{
            const req=route.request(),path=new URL(req.url()).pathname;
            const send=(data:unknown)=>route.fulfill({status:200,contentType:"application/json",body:JSON.stringify({status:200,data,message:"OK"})});
            if(path.includes("dimension-definitions")){
                sharedRequests.push(path);
                return route.fulfill({status:503,contentType:"application/json",body:JSON.stringify({status:503,message:"shared definitions unavailable"})});
            }
            if(path==="/api/menu/tree")return send(menus());
            if(path==="/api/session/status")return send({authenticated:true,remainingSeconds:3600});
            if(path==="/api/keycloak/auth/refresh")return send({authenticated:true,expiresIn:3600,portalExpiresIn:3600});
            if(path==="/api/workbench/audit")return send(null);
            if(!["GET","HEAD","OPTIONS"].includes(req.method())){writes.push(path);return route.fulfill({status:405,body:"unexpected write"});}
            if(path==="/api/modeling/authorization")return send({canModel:true,canReleaseModels:true,canSelectDepartment:false,departmentCode:"FINANCE",departments:[{code:"FINANCE",name:"财务部门"}]});
            if(path==="/api/modeling/model-specs/creation-context")return send({planId:plan,departmentCode:"FINANCE",writable:true});
            if(path==="/api/modeling/model-specs/implementation/capabilities")return send({
                adapter:"postgres",inputModesByModelType:{SOURCE:["GENERATED"],DIMENSION:["PHYSICAL_ASSET","UPSTREAM_MODEL","GENERATED"],FACT:["PHYSICAL_ASSET","UPSTREAM_MODEL"],SUMMARY:["UPSTREAM_MODEL"],APPLICATION:["UPSTREAM_MODEL"]},
                loadStrategies:["FULL","INCREMENTAL"],materializationsByLoadStrategy:{FULL:["table","view"],INCREMENTAL:["incremental"]},settingKeys:[],partitionFieldsSupported:false,incrementalKeyRequired:true});
            const domains=[{id:"30000000-0000-0000-0000-000000000002",code:"FINANCE",name:"财务分类",parentCode:null,lifecycleStatus:"ACTIVE"},
                {id:domain,code:"FINANCE_ACCOUNT",name:"财务数据域",parentCode:"FINANCE",parent:{id:"30000000-0000-0000-0000-000000000002"},lifecycleStatus:"ACTIVE"}];
            if(path==="/api/catalog/domains/tree")return send([{...domains[0],children:[domains[1]]}]);
            if(path==="/api/catalog/domains")return send({content:domains,totalElements:2});
            if(path==="/api/modeling/model-specs/workbench")return send({content:[],totalElements:0,page:0,size:10,totalPages:0});
            if(path.endsWith("/baseline/sources"))return send({bindings:[],totalPages:0});
            if(path==="/api/modeling/model-specs/access-capabilities")return send({});
            if(path==="/api/modeling/metadata-standards")return send({content:[]});
            return send([]);
        });
        await page.goto("/#/data-modeling/dimensions/workbench?createKind=dimension-table");
        await page.getByRole("button",{name:"业务定义",exact:true}).click();
        const name=page.locator('input[aria-label="表中文名"]');
        await expect(name).toBeVisible();
        await expect(page.locator('option[value="DIMENSION_DEFINITION"]')).toHaveCount(0);
        await name.fill("本部门科目维度");
        await page.locator('select[aria-label="数据域"]').selectOption(domain);
        await expect(page.locator('select[aria-label="维度"]')).toHaveCount(0);
        await expect(page.getByText("请选择一个维度",{exact:true})).toHaveCount(0);
        await expect(page.locator('textarea[aria-label="描述"]')).toBeEditable();
        await page.screenshot({path:info.outputPath(`department-dimension-${width}.png`),fullPage:true});
        expect(sharedRequests).toEqual([]);expect(writes).toEqual([]);expect(errors).toEqual([]);
        const sizes=await page.evaluate(()=>({width:document.documentElement.clientWidth,scroll:document.documentElement.scrollWidth}));
        expect(sizes.scroll).toBeLessThanOrEqual(sizes.width+1);
    });
}
