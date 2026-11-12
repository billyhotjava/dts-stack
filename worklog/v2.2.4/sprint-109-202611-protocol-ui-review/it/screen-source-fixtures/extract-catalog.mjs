import fs from 'node:fs';import path from 'node:path';import vm from 'node:vm';import assert from 'node:assert/strict';import crypto from 'node:crypto';
const root=path.resolve(process.argv[2]),output=process.argv[3],base='source/dts-platform-webapp/src/analytics/pages/screens/',files=[];
function read(name){const p=base+name;files.push(p);return fs.readFileSync(path.join(root,p),'utf8');}
function declarations(source){return source.replace(/^import .*?;\s*$/gm,'').replace(/export const /g,'const ').replace(/:\s*(?:ComponentConfigSchema|ConfigField|ConfigGroup|ComponentCategory)(?:\[\])?(?=\s*=|\s*=>)/g,'').replace(/:\s*Record<string,\s*(?:unknown|ConfigGroup)>/g,'').replace(/:\s*number(?:\[\])+(?=\s*=)/g,'').replace(/:\s*string(?=\s*[,)]|\s*=>)/g,'');}
const types=read('configSchema/types.ts'),groups=types.slice(types.indexOf('export const STANDARD_GROUPS'));
const library=declarations(read('componentLibrary.ts')).replace('new Date(Date.now() + 24 * 3600 * 1000).toISOString()',JSON.stringify('2026-11-12T00:00:00.000Z'));
const schemaNames=['common','basic','enterprise','table','charts','datav','filters','three-d'];
const schemas=schemaNames.map(name=>declarations(read('configSchema/schemas/'+name+'.ts'))).join('\n');
const code="(function(){'use strict';\n"+declarations(groups)+'\n'+library+'\n'+schemas+"\nreturn {library:componentLibrary,groups:STANDARD_GROUPS,schemas:[...BASIC_SCHEMAS,...ENTERPRISE_SCHEMAS,...TABLE_SCHEMAS,...CHART_SCHEMAS,...DATAV_SCHEMAS,...FILTER_SCHEMAS,...THREE_D_SCHEMAS]};}())";
const catalog=vm.runInNewContext(code,Object.create(null),{timeout:1500,contextCodeGeneration:{strings:false,wasm:false}});
assert.ok(catalog.library.length>3);assert.ok(catalog.schemas.length>50);assert.equal(new Set(catalog.schemas.map(x=>x.type)).size,catalog.schemas.length);
let fieldCount=0,conditionalFields=0;for(const schema of catalog.schemas){assert.ok(Array.isArray(schema.fields));fieldCount+=schema.fields.length;for(const field of schema.fields){assert.equal(typeof field.key,'string');assert.equal(typeof field.label,'string');if(field.showIf){assert.equal(typeof field.showIf,'function');conditionalFields++;field.showIf({});}}}
const sourceSha256=Object.fromEntries(files.map(name=>[name,crypto.createHash('sha256').update(fs.readFileSync(path.join(root,name))).digest('hex')]));
const metadata={source_files_sha256:sourceSha256,categories:catalog.library.length,library_items:catalog.library.reduce((n,c)=>n+c.items.length,0),schemas:catalog.schemas.length,fields:fieldCount,conditional_fields:conditionalFields,fixed_default_override:'countdown targetTime=2026-11-12T00:00:00.000Z for reproducible static review',scope:'Source definitions only; static rendering is a fixed review example; plugins and customer data are not loaded'};
fs.writeFileSync(output,'/* Generated from the source files and hashes recorded below. No product API client is included. */\nwindow.DTS_SCREEN_CATALOG='+code+';\nwindow.DTS_SCREEN_CATALOG_META='+JSON.stringify(metadata,null,2)+';\n');
console.log(JSON.stringify(metadata));
