(function () {
 'use strict';var D=window.DTS_D,S=window.DTS_SESSION;if(!D||!S)return;
 var snapshot=S.read('modelDelivery'),states={QUEUED:'等待执行',WAITING_INPUT:'等待输入',RUNNING:'运行中',SUCCEEDED:'成功',FAILED:'失败',CANCELLED:'已取消',ACTIVE:'已启用',PAUSED:'已暂停'};
 // Read-only view projection; canonical runs remain in the existing modelDelivery session module.
 Object.keys(snapshot&&snapshot.executions||{}).forEach(function(id){(snapshot.executions[id]||[]).forEach(function(run){if(!run.jobId)return;D.data.runs.push({id:run.id,run:run.id,name:'模型加工 · r'+run.modelRevision,kind:'模型加工',state:states[run.state]||run.state,start:run.createdAt,finish:run.finishedAt||'—',duration:'未执行真实计算',message:run.message,dag:run.jobId,steps:[]});});});
 var original=D.setPage;
 D.setPage=function(title,actions,body){
  var params=new URLSearchParams(location.search),id=params.get('modelId'),runId=params.get('runId'),jobId=params.get('jobId'),shared=S.read('modelDelivery');
  if(id&&['instances','elt','backfill'].indexOf(D.view)>=0){
   var jobs=shared&&shared.jobs||{},job=Object.keys(jobs).map(function(key){return jobs[key];}).find(function(row){return row.modelSpecId===id&&(!jobId||row.id===jobId);}),runs=shared&&shared.executions&&shared.executions[id]||[],run=runId?runs.find(function(row){return row.id===runId;}):null;
   var pairs=runId&&!run?[]:run?[['运行编号',run.id],['模型修订','r'+run.modelRevision],['加工任务',run.jobId],['目标结构',run.targetId],['方式',run.kind],['状态',states[run.state]||run.state],['范围',run.range?run.range.from+' 至 '+run.range.to:'历史记录未登记范围'],['预算',run.maxRows?run.maxRows+'行 / '+run.timeout+'秒':'历史记录未登记预算']]:job?[['加工任务',job.id],['模型修订','r'+job.modelRevision],['实现修订','i'+job.implementationRevision],['目标结构',job.targetId],['任务状态',states[job.state]||job.state]]:[];
   body=D.panel('来自模型工作台的固定版本',pairs.length?D.kv(pairs)+'<p>读取当前浏览器会话中同一份部署和运行记录，没有创建另一套任务或加工代码。</p>':'<p role="alert">指定记录不可用，请回到原模型核对；没有切换到其他模型或运行。</p>')+'<p><a class="button" href="modeling-native.html?view=dimensions-workbench&modelSpecId='+encodeURIComponent(id)+'&step=delivery">返回原模型工作台</a></p>'+body;
  }
  original(title,actions,body);
 };
 D.render();
}());
