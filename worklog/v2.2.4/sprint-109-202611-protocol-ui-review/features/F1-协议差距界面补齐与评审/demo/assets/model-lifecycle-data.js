(function () {
 'use strict';
 var L=window.DTS_MODEL_DELIVERY,S=window.DTS_SESSION;
 if(!L)return;
 var state=L.state;
 L.remember=function(model){
  var list=state.revisions[model.id]||(state.revisions[model.id]=[]);
  if(!list.some(function(row){return row.revision===model.revision;}))list.push({revision:model.revision,snapshot:L.copy(model),savedAt:new Date().toISOString()});
 };
 L.savedRevision=function(id,revision){return (state.revisions[id]||[]).find(function(row){return row.revision===Number(revision);});};
 L.releaseRecord=function(id,revision){
  return [state.published[id],state.deliveries[id]].concat(state.history[id]||[]).find(function(row){return row&&row.candidate&&row.modelRevision===Number(revision)&&row.candidate.status==='PUBLISHED';});
 };
 L.definitionIssues=function(model){
  var issues=[];
  if(!model.saved)issues.push('先保存模型定义。');
  if(!model.name.trim()||!model.description.trim())issues.push('模型名称和业务说明不能为空。');
  if(!/^[A-Za-z_][A-Za-z0-9_]*$/.test(model.code))issues.push('模型编码无效。');
  var names=model.fields.map(function(field){return field.name;});
  if(!names.length||names.some(function(name){return !/^[A-Za-z_][A-Za-z0-9_]*$/.test(name);})||new Set(names).size!==names.length)issues.push('字段名称不能为空、重复或包含无效字符。');
  if(model.layer==='DWD'&&!model.grain&&!model.fields.some(function(field){return field.pk;}))issues.push('明细模型需声明主键或业务粒度。');
  model.fields.forEach(function(field){if(!field.securityLevel)issues.push(field.name+' 尚未设置字段密级。');var binding=window.DTS_MODEL_FLOW.bindingStatus(field);if(['STALE','UNKNOWN','TYPE_MISMATCH'].indexOf(binding)>=0)issues.push(field.name+' 的标准引用需要核对。');});
  return issues;
 };
 L.publishDefinition=async function(id){
  var model=L.model(id),issues=L.definitionIssues(model);
  if(issues.length)return issues.join(' ');
  var revision=model.revision,definition=L.definition(model),checksum=await L.hash(definition);
  if(L.model(id).revision!==revision||L.definition(L.model(id))!==definition)return '模型在检查期间已变化，请重新核对。';
  var old=state.published[id];
  if(old&&old.modelRevision===revision&&old.definitionStatus==='WITHDRAWN')return '该修订已撤回，请创建新修订后发布；已有任务仍保留。';
  if(old&&old.modelRevision===revision&&old.modelChecksum===checksum)return '';
  if(old&&old.modelRevision===revision)return '同一修订的定义已变化，请先保存为新修订。';
  L.remember(model);
  var record=L.empty(model),version=old?(old.publicationVersion||1)+1:1;
  Object.assign(record,{definition:definition,modelSnapshot:L.copy(model),modelChecksum:checksum,publicationVersion:version,candidate:{id:'definition-'+id+'-r'+revision,version:version,status:'PUBLISHED',matchesCurrentModel:true},publishedAt:new Date().toISOString()});
  record.implementationPin=L.versionPin(model,record,old);
  if(old)state.history[id]=(state.history[id]||[]).concat([L.copy(old)]);
  state.deliveries[id]=record;state.published[id]=L.copy(record);
  model.state='已发布';model.release='定义 v'+version+' · r'+revision+'（示例）';
  S.save();return '';
 };
 L.withdrawDefinition=function(id,revision){
  var record=state.published[id];
  if(!record||record.modelRevision!==Number(revision))return '发布版本已变化，请刷新后核对。';
  record.definitionStatus='WITHDRAWN';record.withdrawnAt=new Date().toISOString();
  var delivery=state.deliveries[id];if(delivery&&delivery.candidate.id===record.candidate.id)delivery.definitionStatus='WITHDRAWN';
  S.save();return '';
 };
 L.deployment=function(id,env){return state.deployments[id+'@'+(env||'dev')]||null;};
 L.job=function(id,env){return state.jobs[id+'@'+(env||'dev')]||null;};
 L.productionRecord=function(id){var job=L.job(id,'dev'),deploy=L.deployment(id,'dev');return L.releaseRecord(id,job?job.modelRevision:deploy?deploy.modelRevision:state.published[id]&&state.published[id].modelRevision);};
 L.structureDiff=function(before,after){
  if(!before)return after.fields.map(function(field){return {kind:'新增字段',name:field.name,detail:field.type,destructive:false};});
  var rows=[];
  ['name','code','type','layer','domain','category','department','grain'].forEach(function(key){if(JSON.stringify(before[key])!==JSON.stringify(after[key]))rows.push({kind:'模型属性',name:key,detail:String(before[key]||'未设置')+' → '+String(after[key]||'未设置'),destructive:key==='layer'||key==='code'});});
  before.fields.forEach(function(field){var next=after.fields.find(function(row){return row.name===field.name;});if(!next)rows.push({kind:'删除字段',name:field.name,detail:'现有数据需迁移',destructive:true});else if(next.type!==field.type||String(next.length||'')!==String(field.length||'')||String(next.precision||'')!==String(field.precision||'')||String(next.scale||'')!==String(field.scale||'')||next.nullable!==field.nullable)rows.push({kind:'结构变化',name:field.name,detail:field.type+' → '+next.type+'；核对长度、精度和空值约束',destructive:true});else if(next.label!==field.label||next.securityLevel!==field.securityLevel||next.standard!==field.standard||next.standardElementVersion!==field.standardElementVersion||next.standardElementId!==field.standardElementId)rows.push({kind:'描述或治理变化',name:field.name,detail:(field.label||field.name)+' → '+(next.label||next.name)+'；密级 '+field.securityLevel+' → '+next.securityLevel,destructive:false});});
  after.fields.forEach(function(field){if(!before.fields.some(function(row){return row.name===field.name;}))rows.push({kind:'新增字段',name:field.name,detail:field.type,destructive:!field.nullable&&!field.defaultValue});});
  if(before.description!==after.description)rows.push({kind:'业务说明',name:'description',detail:before.description+' → '+after.description,destructive:false});
  if(JSON.stringify(before.transform)!==JSON.stringify(after.transform)||JSON.stringify(before.implementation)!==JSON.stringify(after.implementation)||JSON.stringify(before.inputConfig)!==JSON.stringify(after.inputConfig))rows.push({kind:'加工或输入配置',name:'implementation',detail:'加工任务需重新核对部署；不自动重算',destructive:false});
  return rows;
 };
 L.deployStructure=function(id,env,owner,mode,revision){
  var record=revision?L.releaseRecord(id,revision):state.published[id];
  if(!record)return '请先发布模型定义，再选择该版本部署结构。';
  if(record.definitionStatus==='WITHDRAWN')return '该定义已撤回，不能用于新的结构部署；已有任务不受影响。';
  var snapshot=record.modelSnapshot,old=L.deployment(id,env),diff=L.structureDiff(old&&L.savedRevision(id,old.modelRevision).snapshot,snapshot),issues=window.DTS_IMPLEMENTATION_SETTINGS.validate(snapshot,'build');
  if(issues.length)return issues.join(' ');
  if(diff.some(function(row){return row.destructive;}))return '包含可能影响现有数据的结构变化，请先安排新表迁移与切换；本次未覆盖现有结构。';
  if(owner==='SOURCE_MANAGED')return '该目标由数据接入维护结构，建模只引用；请到数据集成核对后绑定，不重复执行建表。';
  if(mode==='failed')return '结构部署失败示例：目标连接不可用；原部署和已启用任务保持原样。';
  var deployment={id:'target-'+id+'-'+env,modelSpecId:id,modelRevision:record.modelRevision,checksum:record.modelChecksum,environment:env,owner:owner,datasourceId:'demo-pg',relation:record.modelingResult.targetRelation,state:'DEPLOYED',observedAt:new Date().toISOString()};
  state.deployments[id+'@'+env]=deployment;
  record.modelingResult={state:'SUCCEEDED',targetRelation:deployment.relation,matchesCurrentTarget:true};
  record.steps.find(function(step){return step.key==='materialization';}).state='SUCCEEDED';
  var delivery=state.deliveries[id];if(delivery&&delivery.candidate.id===record.candidate.id){delivery.modelingResult=L.copy(record.modelingResult);delivery.steps.find(function(step){return step.key==='materialization';}).state='SUCCEEDED';}
  L.model(id).build='结构已部署 r'+record.modelRevision+'（示例）';S.save();return '';
 };
 L.deployJob=function(id,env,revision){
  var deploy=L.deployment(id,env),record=L.releaseRecord(id,revision||deploy&&deploy.modelRevision);
  if(!deploy||!record||deploy.modelRevision!==record.modelRevision)return '选择该环境已部署的结构版本；未按最新草稿替换运行版本。';
  if(record.definitionStatus==='WITHDRAWN')return '该定义已撤回，不能用于新的任务部署。';
  var issues=window.DTS_IMPLEMENTATION_SETTINGS.validate(record.modelSnapshot,'build');
  if(issues.length)return issues.join(' ');
  var old=L.job(id,env);
  state.jobs[id+'@'+env]={id:'job-'+id+'-'+env,modelSpecId:id,modelRevision:record.modelRevision,implementationRevision:record.implementationPin.implementationRevision,implementationRef:record.modelChecksum,targetId:deploy.id,environment:env,state:old&&old.modelRevision===record.modelRevision?old.state:'PAUSED',deployedAt:new Date().toISOString()};
  S.save();return '';
 };
 L.setJobState=function(id,env,enabled){var job=L.job(id,env);if(!job)return '加工任务尚未部署。';job.state=enabled?'ACTIVE':'PAUSED';S.save();return '';};
 L.facts=function(id){return state.moduleFacts[id]||(state.moduleFacts[id]={input:'READY',quality:'NOT_RUN',catalog:'NOT_REGISTERED',observedAt:new Date().toISOString()});};
 L.setFacts=function(id,facts){Object.assign(L.facts(id),facts,{observedAt:new Date().toISOString()});S.save();};
 L.createRun=function(id,options){
  var job=L.job(id,options.environment),deploy=L.deployment(id,options.environment);
  if(!job||!deploy||job.targetId!==deploy.id||job.modelRevision!==deploy.modelRevision)return {error:'该环境尚无匹配的加工任务和目标结构。'};
  if(job.state!=='ACTIVE')return {error:'加工任务已暂停，请先明确启用；模型定义仍可编辑与发布。'};
  if(!['TRIAL','INITIALIZE','INCREMENTAL','BACKFILL'].includes(options.kind))return {error:'请选择运行方式。'};
  if(!options.from||!options.to||options.from>options.to)return {error:'请填写有效的起止日期，不能默认扫描全量历史。'};
  if(!Number.isFinite(options.maxRows)||options.maxRows<=0||options.maxRows>10000000||!Number.isFinite(options.timeout)||options.timeout<=0||options.timeout>3600)return {error:'扫描预算为1～10000000行，超时为1～3600秒；超过预算需重新制定运行计划。'};
  if(options.kind==='TRIAL'&&(options.environment==='prod'||options.maxRows>100000))return {error:'试算使用验证环境且扫描预算不超过100000行。'};
  if(options.kind==='INITIALIZE'&&!options.confirmed)return {error:'首次装载需要确认初始化范围和目标写入方式。'};
  var record=L.releaseRecord(id,job.modelRevision),settings=window.DTS_IMPLEMENTATION_SETTINGS.settings(record.modelSnapshot);
  if(options.kind==='INCREMENTAL'&&settings.loadStrategy!=='INCREMENTAL')return {error:'当前加工版本未配置增量策略，请先完善并部署增量实现。'};
  var facts=L.facts(id),previous=state.executions[id]||[],run={id:'run-'+id+'-'+(previous.length+1),modelSpecId:id,modelRevision:job.modelRevision,modelChecksum:record.modelChecksum,candidateId:record.candidate.id,jobId:job.id,targetId:deploy.id,environment:options.environment,kind:options.kind,range:{from:options.from,to:options.to},maxRows:options.maxRows,timeout:options.timeout,concurrency:1,state:facts.input==='READY'?'QUEUED':'WAITING_INPUT',message:facts.input==='READY'?'已生成运行计划（静态示例，未提交计算）':'输入'+(facts.input==='UNAVAILABLE'?'状态暂不可用':'范围尚未就绪')+'，仅本次运行等待',createdAt:new Date().toISOString(),inputIdentity:{batchId:'example-batch-'+facts.observedAt},inputCount:0,inputIssueCount:0,rows:[]};
  state.executions[id]=previous.concat([run]);S.save();return {error:'',run:run};
 };
 L.finishRun=function(id,runId,result){
  var run=(state.executions[id]||[]).find(function(row){return row.id===runId;});
  if(!run||!['QUEUED','WAITING_INPUT','RUNNING'].includes(run.state))return '该运行已结束，不能重复写入结果。';
  if(result==='SUCCEEDED'&&L.facts(id).input!=='READY')return '输入条件未就绪，不能载入成功反馈。';
  run.state=result;run.finishedAt=new Date().toISOString();run.message=result==='SUCCEEDED'?'固定成功反馈；未执行后台、写入实物表或核算扫描量。':result==='CANCELLED'?'已取消本次静态运行计划；其他状态保留。':'固定失败反馈：计算资源不可用；上一成功批次保留。';
  if(result==='SUCCEEDED'){
   run.asOf=run.range.to;run.dataChecksum='example-'+run.id;
   if(run.kind!=='TRIAL'){
    var record=L.releaseRecord(id,run.modelRevision);record.dataRunId=run.id;
    var current=state.deliveries[id];if(current&&current.candidate.id===record.candidate.id)current.dataRunId=run.id;
   }
  }
  S.save();return '';
 };
 L.forkRevision=function(id,revision){
  var source=L.savedRevision(id,revision),current=L.model(id);
  if(!source)return '所选修订不存在。';
  L.remember(current);var draft=L.copy(source.snapshot);draft.revision=current.revision+1;draft.state='草稿';draft.saved=true;draft.release=current.release;draft.build=current.build;draft.restoredFrom=Number(revision);
  var index=window.DTS_MODELING_DATA.models.findIndex(function(row){return row.id===id;});window.DTS_MODELING_DATA.models[index]=draft;L.remember(draft);S.save();return '';
 };
 L.ready=L.ready.then(function(){
  if(L.initializationError||state.lifecycleInitialized)return;
  Object.keys(state.published).forEach(function(id){var record=state.published[id];L.remember(record.modelSnapshot);if(record.modelingResult.state==='SUCCEEDED'){
   state.deployments[id+'@dev']={id:'target-'+id+'-dev',modelSpecId:id,modelRevision:record.modelRevision,checksum:record.modelChecksum,environment:'dev',owner:'MODEL_DEPLOYED',datasourceId:'demo-pg',relation:record.modelingResult.targetRelation,state:'DEPLOYED',observedAt:new Date().toISOString(),baseline:true};
   if(!record.implementationPin)record.implementationPin=L.versionPin(record.modelSnapshot,record,null);
   state.jobs[id+'@dev']={id:'job-'+id+'-dev',modelSpecId:id,modelRevision:record.modelRevision,implementationRevision:record.implementationPin.implementationRevision,implementationRef:record.modelChecksum,targetId:'target-'+id+'-dev',environment:'dev',state:'ACTIVE',baseline:true};
  }});
  window.DTS_MODELING_DATA.models.forEach(L.remember);state.lifecycleInitialized=true;S.save();
 });
}());
