const {createRequire}=require("module"),fs=require("fs");
const root="/opt/prod/s10/v2.2.4/source/dts-platform-webapp",r=createRequire(fs.realpathSync(root+"/node_modules/vite/package.json"));
r("esbuild").build({
 entryPoints:["/tmp/f3-definition-publication-ui/review.tsx"],bundle:true,outfile:"/tmp/f3-definition-publication-ui/review.js",
 target:"chrome95",jsx:"automatic",nodePaths:[root+"/node_modules"],alias:{"@":root+"/src"},
 define:{"process.env.NODE_ENV":'"production"',"import.meta.env":"{}"},loader:{".svg":"dataurl",".woff2":"file",".woff":"file"},
 plugins:[{name:"isolated-review-api",setup(b){
  b.onResolve({filter:/^\.\/ModelPublishDialog$/},()=>({path:"unused-build-dialog",namespace:"review-unused"}));
  b.onLoad({filter:/.*/,namespace:"review-unused"},()=>({loader:"js",contents:"export function ModelPublishDialog(){return null}"}));
  b.onResolve({filter:/^@\/api\/apiClient$/},()=>({path:"client",namespace:"review"}));
  b.onLoad({filter:/.*/,namespace:"review"},()=>({loader:"js",contents:`async function send(o,method){
 const u=new URL("/api"+o.url,location.origin);Object.entries(o.params||{}).forEach(([k,v])=>u.searchParams.set(k,String(v)));
 const r=await fetch(u,{method,headers:{"Content-Type":"application/json"},...(method==="POST"?{body:JSON.stringify(o.data)}:{})});
 const body=await r.json();if(!r.ok)throw {response:{status:r.status,data:body}};return body;}
 export default {get:o=>send(o,"GET"),post:o=>send(o,"POST")};`}));
 }}]
}).catch(e=>{console.error(e);process.exit(1)});
