from pathlib import Path
import re,json,hashlib,subprocess,sys
r=Path(sys.argv[1]);s=r/'worklog/v2.2.4/sprint-109-202611-protocol-ui-review';a=s/'features/F1-协议差距界面补齐与评审/demo/assets';f='source/dts-platform-webapp/src/pages/data-modeling/prototype/';j='source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/'
paths=[f+'ModelImplementationBindingFields.tsx',f+'ModelSourceInventoryDialog.tsx',f+'ModelUpstreamSelector.tsx',f+'ModelVisualTransformationFields.tsx',f+'services/modelInputIdentity.ts',f+'services/upstreamPinAdoption.ts',j+'ModelImplementationInputPolicy.java']
text={p:(r/p).read_text() for p in paths};policy=text[j+'ModelImplementationInputPolicy.java'];types={'SOURCE':'贴源表','DIMENSION':'维度表','FACT':'明细表','SUMMARY':'汇总表','APPLICATION':'应用表'};body=policy[policy.index('private static boolean allows('):policy.index('static Map<ModelType')];modes={}
for keys,expression in re.findall(r'case ([A-Z, ]+) -> (.*?);',body):
 for key in keys.split(','):modes[types[key.strip()]]=re.findall(r'InputMode\.([A-Z_]+)',expression)
node=r'''const fs=require('fs'),vm=require('vm'),box={window:{DTS_MODELING_DATA:{},DTS_MODEL_DELIVERY:{copy:x=>JSON.parse(JSON.stringify(x))}}};vm.runInNewContext(fs.readFileSync(process.argv[1],'utf8'),box);const N=box.window.DTS_MODEL_INPUT,types=['贴源表','维度表','明细表','汇总表','应用表'],modes={},pairs=[];for(const type of types){modes[type]=N.allowedModes({type});for(const upstream of types.concat(['维度']))pairs.push({owner:type,upstream,allowed:N.allowedUpstream({id:'owner',type},{id:'upstream',type:upstream})});}process.stdout.write(JSON.stringify({modes,pairs}));'''
probe=json.loads(subprocess.check_output(['node','-e',node,str(a/'model-input-data.js')]).decode());assert probe['modes']==modes,(modes,probe['modes'])
for pair in probe['pairs']:
 owner,upstream=pair['owner'],pair['upstream'];expected=False
 if owner=='明细表':expected=upstream in ['贴源表','明细表']
 if owner=='汇总表':expected=upstream in ['维度表','明细表','汇总表']
 if owner=='应用表':expected=upstream in ['维度表','明细表','汇总表','应用表']
 assert pair['allowed']==expected,pair
assert 'case SOURCE, DIMENSION -> false;' in policy
assert 'upstream.modelType() == ModelType.SOURCE || upstream.modelType() == ModelType.FACT' in policy
assert 'upstream.modelType() != ModelType.SOURCE && upstream.modelType() != ModelType.APPLICATION' in policy
assert 'case APPLICATION -> upstream.modelType() != ModelType.SOURCE;' in policy
for p,markers in {f+'ModelSourceInventoryDialog.tsx':['登记输入源表','登记并确认','expectedCurrentVersion','expectedConfirmedVersion','来源数据集'],f+'ModelUpstreamSelector.tsx':['搜索模型名称','更新引用','更新后将重新检查字段映射','打开上游完善','rows.slice(currentPage * 10'],f+'ModelImplementationBindingFields.tsx':['直接选择输入源表','引用已有上游模型','按模型生成','DATE_DIMENSION','SCHEMA_ONLY']}.items():
 for marker in markers:assert marker in text[p],(p,marker)
subprocess.run(['node',str(s/'it/extract-model-input-identity.mjs'),str(r),'--check'],check=True)
report={'result':'PASS','scope':'Source-grounded input mode controls, source inventory, pinned upstream selector and extracted semantic source reconciliation; browser behavior verified separately','source_sha256':{p:hashlib.sha256((r/p).read_bytes()).hexdigest() for p in paths},'input_modes_by_model_type':modes,'upstream_type_matrix':probe['pairs'],'input_identity_rules':'EXTRACTED_EXACTLY_FROM_PRODUCT','static_boundaries':['Registration writes only existing modeling session sourceInventory and references existing catalog asset IDs','Design/implementation pins are local static snapshot identifiers; dbtUniqueId model.review.* is not a backend compiler result','Raw ODS/STG scope policy remains unchanged; controlled standardization stays an approved proposal','No backend requests, product source changes, formal build or deployment by this work'],'remaining_workbench_gaps':['Migrate initial fixed-source example configurations to explicit versioned input references without breaking approved standardization/funding proposals','Source relation graph must consume current explicit inputConfig instead of old fixed transform.source','Complete date-generation parameter controls and static preview against native source','Business definition fact/time semantics, dimension references and application scenario','Complete code workspace and separate definition/implementation draft-save-submit controls','Full platform native page and interaction parity audit remains GAP'],'full_ui_coverage':'GAP','customer_chrome95':'NOT_RUN','backend':'NOT_RUN','build':'NOT_RUN','deployment':'NOT_RUN'}
if '--write-report' in sys.argv[2:]:(s/'it/model-input-source-verification.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
print(json.dumps(report,ensure_ascii=False,indent=2))
