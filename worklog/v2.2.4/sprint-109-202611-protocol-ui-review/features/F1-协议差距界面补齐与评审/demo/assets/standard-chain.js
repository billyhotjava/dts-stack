(function () {
 'use strict';var C=window.DTS_STANDARD_CHAIN={};
 C.data=function(){return window.DTS_MODELING_DATA;};
 C.basisLabel=function(record){return (record.basisDocuments||[]).map(function(ref){var doc=C.data().standardDocuments.find(function(row){return row.id===ref.id;});return (doc?doc.name:'未找到文件')+' v'+ref.version+(doc&&doc.version!==ref.version?'（当前 v'+doc.version+'，请核对）':'');}).join('；')||'未关联依据文件';};
 C.documentStandards=function(id){return C.data().standards.fields.filter(function(field){return (field.basisDocuments||[]).some(function(ref){return ref.id===id;});});};
 C.documentCodeSets=function(id){return C.data().standards.codes.filter(function(code){return (code.basisDocuments||[]).some(function(ref){return ref.id===id;});});};
 C.codeReferences=function(code){return C.data().standards.fields.filter(function(field){return field.codeSet===code;});};
 C.impact=function(id){return {bindings:window.DTS_MODEL_FLOW.references(id),rules:window.DTS_QUALITY_DATA.rules.filter(function(rule){return rule.standardElementId===id&&rule.enabled&&rule.status==='已发布';})};};
 C.publish=function(id,reason,changes){
  var field=C.data().standards.fields.find(function(row){return row.id===id;});if(!field)return '数据元已不存在。';if(!reason.trim())return '请填写版本变更说明。';
  var next=changes||field.pendingEdit||{},version=Number(field.version)+1;
  if(!field.versions)field.versions=[{version:field.version,name:field.name,dataType:field.dataType,definition:field.definition,basisDocuments:JSON.parse(JSON.stringify(field.basisDocuments||[]))}];
  Object.assign(field,next);delete field.pendingEdit;field.version=version;field.changeReason=reason;field.versions.push({version:version,name:field.name,dataType:field.dataType,definition:field.definition,nullable:field.nullable,minimum:field.minimum,maximum:field.maximum,codeSet:field.codeSet||'',basisDocuments:JSON.parse(JSON.stringify(field.basisDocuments||[])),reason:reason});window.DTS_SESSION.save();return '';
 };
 C.ruleStatus=function(rule){var field=C.data().standards.fields.find(function(row){return row.id===rule.standardElementId;});return !rule.standardElementId?'UNBOUND':!field?'UNKNOWN':Number(rule.standardElementVersion)!==Number(field.version)?'STALE':'CURRENT';};
 C.rulePreview=function(rule){
  var field=C.data().standards.fields.find(function(row){return row.id===rule.standardElementId;}),dataset=window.DTS_QUALITY_DATA.datasets.find(function(row){return row.id===rule.datasetId;});
  if(!field||!dataset)return {error:'关联的数据元或数据资产未找到。'};
  if(!/^[A-Za-z_][A-Za-z0-9_]*$/.test(field.code))return {error:'标准字段名不适合作为检测字段，请核对。'};
  var table=dataset.schema+'.'+dataset.table,column=field.code,where='',reference=null;
  if(rule.standardCheck==='required')where=column+' IS NULL';
  else if(rule.standardCheck==='range'){var min=field.minimum==null||field.minimum===''?null:Number(field.minimum),max=field.maximum==null||field.maximum===''?null:Number(field.maximum),limits=[];if(min!==null&&!Number.isFinite(min)||max!==null&&!Number.isFinite(max)||min!==null&&max!==null&&max<min)return {error:'金额范围无效，请先核对数据元的最小值和最大值。'};if(min!==null)limits.push(column+' < '+min);if(max!==null)limits.push(column+' > '+max);if(!limits.length)return {error:'数据元尚未设置金额范围，请先完善标准或人工处理。'};where=limits.join(' OR ');}
  else if(rule.standardCheck==='code'){reference=C.data().standards.codes.find(function(row){return row.code===field.codeSet;});if(!reference||!reference.values.length)return {error:'关联码表没有有效码值，不能生成规则。'};where=column+' NOT IN ('+reference.values.map(function(row){return "'"+String(row[0]).replace(/'/g,"''")+"'";}).join(',')+')';}
  else return {error:'该规则未提供标准同步方式，请人工处理。'};
  return {sql:'SELECT * FROM '+table+' WHERE '+where,standardElementVersion:field.version,referenceCode:reference?reference.code:'',referenceCodeVersion:reference?reference.version:null};
 };
 C.syncRules=function(ids){
  var rules=ids.map(function(id){return window.DTS_QUALITY_DATA.rules.find(function(rule){return rule.id===id;});});
  if(!rules.length)return '请选择待同步规则。';
  if(rules.some(function(rule){return !rule||!rule.enabled||rule.status!=='已发布'||C.ruleStatus(rule)!=='STALE';}))return '所选规则状态已变化，请重新预览。';
  var previews=rules.map(C.rulePreview),invalid=previews.find(function(row){return row.error;});if(invalid)return invalid.error;
  rules.forEach(function(rule,index){var preview=previews[index],version=rule.version+1;rule.versions.push({version:version,status:'已发布',sql:preview.sql,standardElementVersion:preview.standardElementVersion,referenceCodeVersion:preview.referenceCodeVersion});Object.assign(rule,preview,{version:version,syncReason:'按当前数据元版本同步（静态示例）'});});window.DTS_SESSION.save();return '';
 };
 C.packageObjects=function(){return {field:{id:'field-project-type',code:'project_type',name:'项目类型',dataType:'STRING',length:'16',definition:'项目主档中的业务类型',domain:'项目资金域',source:'项目主档',security:'内部',version:1,state:'有效',nullable:false,codeSet:'PROJECT_TYPE',basisDocuments:[{id:'doc-project-standard',version:2}],versions:[{version:1,name:'项目类型',dataType:'STRING',codeSet:'PROJECT_TYPE'}]},code:{id:'code-project-type',code:'PROJECT_TYPE',name:'项目类型代码表',dataType:'STRING',domain:'项目资金域',scope:'项目主档',definition:'项目资金演示使用的固定业务类型',version:1,state:'已发布',count:3,values:[['PARK','园区建设'],['SYSTEM','应用系统升级'],['DATACENTER','数据中心扩容']],basisDocuments:[{id:'doc-project-standard',version:2}]}};};
 C.applyPackage=function(name){
  var data=C.data(),payload=C.packageObjects(),changes=[],skipped=[];
  [['fields',payload.field],['codes',payload.code]].forEach(function(pair){if(data.standards[pair[0]].some(function(row){return row.code===pair[1].code;}))skipped.push({kind:pair[0],code:pair[1].code,name:pair[1].name});else{if(data.standards[pair[0]].some(function(row){return row.id===pair[1].id;}))pair[1].id+='-'+Date.now();data.standards[pair[0]].unshift(pair[1]);changes.push({kind:pair[0],id:pair[1].id,code:pair[1].code,name:pair[1].name});}});
  var run={id:'project-package-'+Date.now(),name:name,source:'项目示例包',state:changes.length?'已应用':'无需变更',summary:'新增 '+changes.length+' 项，已存在跳过 '+skipped.length+' 项；未解析所选文件',actor:'示例维护人',time:'当前评审会话',newObjects:changes,skipped:skipped};window.DTS_GOVERNANCE_DATA.packageRuns.unshift(run);window.DTS_SESSION.save();return run;
 };
 C.rollbackPackage=function(run){
  if(!run||run.state!=='已应用'||!run.newObjects)return '该记录没有可回滚的对象快照。';
  var fieldIds=run.newObjects.filter(function(row){return row.kind==='fields';}).map(function(row){return row.id;}),codeNames=run.newObjects.filter(function(row){return row.kind==='codes';}).map(function(row){return row.code;});
  if(fieldIds.some(function(id){return window.DTS_MODEL_FLOW.references(id).length>0;}))return '回滚被阻止：新增数据元已被模型字段引用，请先解除引用。';
  if(window.DTS_QUALITY_DATA.rules.some(function(rule){return fieldIds.indexOf(rule.standardElementId)>=0;}))return '回滚被阻止：新增数据元已被质量规则引用，请先解除引用。';
  if(C.data().standards.fields.some(function(field){return fieldIds.indexOf(field.id)<0&&codeNames.indexOf(field.codeSet)>=0;}))return '回滚被阻止：新增码表被其他数据元引用。';
  run.newObjects.forEach(function(item){C.data().standards[item.kind]=C.data().standards[item.kind].filter(function(row){return row.id!==item.id;});});run.state='已回滚';run.summary='已移除该次新增的示例对象；其他标准保持不变';window.DTS_SESSION.save();return '';
 };
}());
