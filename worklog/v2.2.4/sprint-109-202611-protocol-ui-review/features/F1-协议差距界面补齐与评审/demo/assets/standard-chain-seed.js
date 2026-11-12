(function () {
 'use strict';var d=window.DTS_MODELING_DATA,q=window.DTS_QUALITY_DATA;
 if(!d.standards.chainSeeded){
  d.standards.fields.forEach(function(field){if(field.id==='field-amount'&&field.minimum==null)field.minimum=0;if(!field.basisDocuments)field.basisDocuments=['field-id','field-amount','field-project','field-currency'].indexOf(field.id)>=0?[{id:'doc-project-standard',version:2}]:[];field.versions=[{version:field.version,name:field.name,dataType:field.dataType,definition:field.definition,nullable:field.nullable,codeSet:field.codeSet||'',basisDocuments:JSON.parse(JSON.stringify(field.basisDocuments))}];});
  d.standards.codes.forEach(function(code){if(!code.basisDocuments)code.basisDocuments=code.id==='code-currency'?[{id:'doc-project-standard',version:2}]:[];});
  var document=d.standardDocuments.find(function(row){return row.id==='doc-project-standard';});
  Object.assign(document,{group:'管理制度',updatedAt:'2026-11-09',format:'doc',owner:'项目财务负责人',fileName:'项目资金数据标准管理办法-样例.doc',versions:[{version:2,fileName:'项目资金数据标准管理办法-样例.doc',format:'doc',url:'assets/report-sample.doc',note:'格式样例，非客户现行制度正文',state:'已发布'}],requests:[]});delete document.standardIds;delete document.codeIds;
  d.standardDocuments.push({id:'doc-quality-policy',name:'项目资金数据质量管理规范',group:'数据规范',updatedAt:'2026-11-10',format:'docx',owner:'质量管理负责人',version:1,state:'已发布',fileName:'项目资金数据质量管理规范-样例.docx',versions:[{version:1,fileName:'项目资金数据质量管理规范-样例.docx',format:'docx',url:'assets/report-sample.docx',note:'格式样例',state:'已发布'}],requests:[]});
  d.standardDocuments.push({id:'doc-intake-policy',name:'项目台账数据接入操作规程',group:'操作规程',updatedAt:'2026-11-11',format:'pdf',owner:'接入维护人',version:1,state:'已发布',fileName:'项目台账数据接入操作规程-样例.pdf',versions:[{version:1,fileName:'项目台账数据接入操作规程-样例.pdf',format:'pdf',url:'assets/report-sample.pdf',note:'格式样例',state:'已发布'}],requests:[]});
  d.models.forEach(function(model){if(model.id==='model-draft')model.description='按付款流水号保留一行；关联项目与合同；金额币种为人民币。';});
  d.standards.chainSeeded=true;
 }
 q.chainSeeded=false;window.DTS_SESSION.attach('quality',q);
 if(!q.chainSeeded){
  [
   {id:'rule-amount-required',name:'实际付款金额完整性',code:'PROJECT_PAYMENT_REQUIRED',type:'完整性',standardElementId:'field-amount',standardElementVersion:2,standardCheck:'required',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE amount IS NULL'},
   {id:'rule-amount-range',name:'实际付款金额范围',code:'PROJECT_PAYMENT_RANGE',type:'有效性',standardElementId:'field-amount',standardElementVersion:2,standardCheck:'range',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE amount < 0'},
   {id:'rule-currency-values',name:'付款币种码值',code:'PROJECT_PAYMENT_CURRENCY',type:'一致性',standardElementId:'field-currency',standardElementVersion:1,referenceCode:'CURRENCY',referenceCodeVersion:1,standardCheck:'code',sql:"SELECT * FROM demo_lake.dwd_project_payment WHERE currency NOT IN ('CNY')"}
  ].forEach(function(item){if(!q.rules.some(function(rule){return rule.id===item.id;}))q.rules.push(Object.assign({severity:'高',datasetId:'orders',enabled:true,version:1,status:'已发布',category:'项目资金',description:'关联项目资金标准的固定规则样例',owner:'项目财务负责人',dataLevel:'内部',frequencyCron:'',versions:[{version:1,status:'已发布',sql:item.sql,standardElementVersion:item.standardElementVersion,referenceCodeVersion:item.referenceCodeVersion||null}]},item));});
  q.runs.push({id:'run-project-amount-v1',jobId:'',ruleId:'rule-amount-range',version:1,standardElementVersion:2,datasetId:'orders',state:'通过',quality:'检查通过',execution:'正常完成',statistics:'EXACT',total:35,failed:0,occurrences:0,sample:false,message:'固定历史批次样例；未执行真实检测',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE amount < 0'});
  q.chainSeeded=true;q.bindingNeedsSeed=true;
 }
}());
