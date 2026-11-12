(function(){
 'use strict';var P=window.DTS_FUNDING_PLAN;
 P.recordReferences=function(record){var schema=P.schema(record.formVersion),fields=(record.standardRefs||[]).map(function(ref){var field=schema&&schema.fields.find(function(item){return item.code===ref.field;});return {code:ref.field,label:field?field.label:ref.field,standard:ref.standard,codeSet:ref.codeSet};});if(schema)schema.fields.filter(function(field){return !field.standard&&field.codeSet&&!fields.some(function(saved){return saved.code===field.code;});}).forEach(function(field){fields.push({code:field.code,label:field.label,standard:null,codeSet:P.copy(field.codeSet)});});return fields;};
 P.references=function(standardId,codeSet){
  if(!standardId&&!codeSet)return [];var rows=[],state=P.state;
  function add(kind,object,id,version,fields,status,href,readonly){fields.forEach(function(field){var standard=field.standard,code=field.codeSet;if(!(standardId&&standard&&standard.id===standardId||codeSet&&code&&code.code===codeSet))return;rows.push({kind:kind,object:object,id:id,formVersion:version,field:field.label||field.field||field.code,fieldCode:field.code||field.field,standard:standard?P.copy(standard):null,codeSet:code?P.copy(code):null,status:status,href:href(field),readonly:readonly});});}
  add('当前表单设计',state.form.name,'current-form',state.form.version,state.form.fields,'已保存设计',function(field){return 'fill-forms.html?field='+encodeURIComponent(field.code);},false);
  state.versions.forEach(function(schema){add('已保存表单版本',schema.name,'form-v'+schema.version,schema.version,schema.fields,'固定版本，只读',function(){return 'fill-summary.html?referenceVersion='+schema.version;},true);});
  state.tasks.forEach(function(task){var schema=P.schema(task.formVersion);if(!schema)return;add('填报任务',task.name,task.id,task.formVersion,schema.fields,task.status,function(){return 'fill-tasks.html?taskId='+encodeURIComponent(task.id)+'&referenceTask='+encodeURIComponent(task.id);},task.status==='已结束');});
  state.records.forEach(function(record){var fields=P.recordReferences(record);add('填报记录',record.data.plan_code||record.id,record.id,record.formVersion,fields,record.status,function(field){return 'fill-entry.html?taskId='+encodeURIComponent(record.taskId)+'&rowId='+encodeURIComponent(record.id)+'#fp-value-'+encodeURIComponent(field.code);},record.status==='已提交');});
  state.batches.forEach(function(batch){batch.snapshot.schemas.forEach(function(schema){add('已确认接入快照',batch.id,batch.id,schema.version,schema.fields,'已确认，只读快照',function(){return 'fill-summary.html?taskId='+encodeURIComponent(batch.snapshot.taskId)+'&fundingBatch='+encodeURIComponent(batch.id);},true);});});
  return rows;
 };
 P.referenceState=function(row){var issues=P.referenceIssues({fields:[{label:row.field,standard:row.standard,codeSet:row.codeSet}]});return row.status+(issues.length?(row.readonly?'；保留原引用，当前标准或码表已变化':'；当前标准或码表需核对'):'；引用版本可用');};
}());
