import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {stripTypeScriptTypes} from 'node:module';
import {createHash} from 'node:crypto';
const repo=process.argv[2]||path.resolve(path.dirname(fileURLToPath(import.meta.url)),'../../../..');
const source='source/dts-platform-webapp/src/pages/data-modeling/prototype/fieldColumnPreferences.ts';
const target='worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F1-协议差距界面补齐与评审/demo/assets/modeling-field-rules.js';
const input=fs.readFileSync(path.join(repo,source),'utf8');
const body=stripTypeScriptTypes(input,{mode:'transform'}).replace(/^export /gm,'');
const result='// Extracted from '+source+'; SHA-256 '+createHash('sha256').update(input).digest('hex')+'\n(function(){\n'+body+'\nwindow.DTS_FIELD_RULES={FIELD_COLUMN_LABELS:FIELD_COLUMN_LABELS,availableFieldColumns:availableFieldColumns,defaultFieldColumns:defaultFieldColumns,normalizeFieldColumnPreferences:normalizeFieldColumnPreferences,moveFieldColumn:moveFieldColumn};\n}());\n';
if(process.argv.includes('--check')){
 if(fs.readFileSync(path.join(repo,target),'utf8')!==result)throw new Error('Field rules differ from current source');
 console.log('PASS field column rules match the product source');
}else{fs.writeFileSync(path.join(repo,target),result);console.log('Extracted field column rules');}
