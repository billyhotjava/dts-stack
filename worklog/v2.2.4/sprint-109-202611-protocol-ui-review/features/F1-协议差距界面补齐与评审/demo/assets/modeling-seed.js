(function () {
 'use strict';var data=window.DTS_MODELING_DATA;

 data.fieldDisplayPreferences={};
 data.standards.fields.find(function(field){return field.id==='field-amount';}).version=2;
 data.standards.fields.push({id:'field-project',code:'project_code',name:'项目编码',dataType:'STRING',length:'32',definition:'项目主档中的稳定项目编码',domain:'项目资金域',source:'项目主档',security:'内部',version:1,state:'有效',nullable:false});
 data.standards.fields.push({id:'field-currency',code:'currency',name:'币种',dataType:'STRING',length:'3',definition:'金额币种代码，本场景只使用人民币',domain:'项目资金域',source:'财务付款台账',security:'内部',version:1,state:'有效',nullable:false,codeSet:'CURRENCY'});
 data.standards.codes.push({id:'code-currency',code:'CURRENCY',name:'币种代码表',dataType:'STRING',domain:'项目资金域',scope:'项目预算、合同与付款',definition:'固定示例币种',version:1,state:'已发布',count:1,values:[['CNY','人民币']]});
 data.models.find(function(model){return model.id==='model-draft';}).fields.push({name:'currency',label:'币种',type:'STRING',pk:false,nullable:false,standard:'币种 v1'});
 data.models.forEach(function(model){model.fields.forEach(function(field){if(field.standard==='实际付款金额 v1')field.standard='实际付款金额 v2';});});
 data.standardDocuments=[{id:'doc-project-standard',name:'项目资金数据标准管理办法',version:2,state:'已发布',standardIds:['field-id','field-amount','field-project','field-currency'],codeIds:['code-currency']}];

 var summary=data.models.find(function(model){return model.id==='model-published';});summary.fields.unshift({name:'project_code',label:'项目编码',type:'STRING',pk:true,nullable:false,standard:'项目编码 v1'});summary.fields.push({name:'record_count',label:'付款笔数',type:'BIGINT',pk:false,nullable:false,standard:'—'});
 data.models.forEach(function(model){
  model.fields.forEach(function(field){
   var match=data.standards.fields.find(function(standard){return field.standard===standard.name+' v'+standard.version;});
   if(match){field.standardElementId=match.id;field.standardElementVersion=match.version;var reference=data.standards.codes.find(function(code){return code.code===match.codeSet;});if(reference){field.referenceCode=reference.code;field.referenceCodeVersion=reference.version;}}
   field.securityLevel='INTERNAL';field.role=field.pk?'KEY':field.type==='DECIMAL'?'MEASURE':field.type==='DATE'?'TIME':'ATTRIBUTE';
   field.sourceFieldRef='src_0.'+(field.name==='total_amount'?'amount':field.name);field.rawType=field.type==='DECIMAL'?'DECIMAL(18,2)':field.type;
   field.length='';field.precision=field.type==='DECIMAL'?'18':'';field.scale=field.type==='DECIMAL'?'2':'';
  });
  model.transform={source:model.layer==='DWS'?'public.dwd_project_payment':'public.ods_project_payment',fieldMappings:model.fields.map(function(field){return {targetField:field.name,sourceField:field.sourceFieldRef};}),casts:{},filters:[],joins:[],groupBy:[],aggregations:[],deduplicateBy:[]};
 });
 summary.fields.find(function(field){return field.name==='record_count';}).role='MEASURE';summary.fields.find(function(field){return field.name==='record_count';}).sourceFieldRef='src_0.record_id';summary.transform.groupBy=['project_code'];summary.transform.aggregations=[{targetField:'total_amount',function:'SUM',sourceField:'src_0.amount'},{targetField:'record_count',function:'COUNT',sourceField:'src_0.record_id'}];summary.transform.fieldMappings.find(function(mapping){return mapping.targetField==='record_count';}).sourceField='src_0.record_id';data.deliveryBaselineSummary=JSON.parse(JSON.stringify(summary));data.deliveryBaselineDetail=JSON.parse(JSON.stringify(data.models.find(function(model){return model.id==='model-draft';})));
 delete data.standards.mappings;
 data.sourceInventory={version:1,bindings:[]};window.DTS_SESSION.attach('modeling',data);
}());
