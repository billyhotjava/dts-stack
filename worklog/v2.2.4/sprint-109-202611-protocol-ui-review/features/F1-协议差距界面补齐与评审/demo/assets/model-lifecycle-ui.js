(function () {
 'use strict';var M=window.DTS_M;if(!M)return;
 var L=window.DTS_MODEL_DELIVERY,W=window.DTS_MODEL_DELIVERY_UI,ui=window.DTS_UI,e=M.e;
 var U=window.DTS_MODEL_LIFECYCLE_UI={environment:'dev'};
 var labels={QUEUED:'等待执行',WAITING_INPUT:'等待输入',RUNNING:'运行中',SUCCEEDED:'成功反馈',FAILED:'失败反馈',CANCELLED:'已取消',ACTIVE:'已启用',PAUSED:'已暂停',TRIAL:'试算',INITIALIZE:'首次装载',INCREMENTAL:'增量更新',BACKFILL:'历史补数',READY:'已就绪',WAITING:'等待数据',UNAVAILABLE:'状态暂不可用',NOT_RUN:'尚未检查',NOT_REGISTERED:'尚未登记',REGISTERED:'已登记',PASSED:'通过反馈'};
 function text(value){return labels[value]||value;}
 function rangeText(run){return run.range?run.range.from+' 至 '+run.range.to:'历史记录未登记范围';}
 function button(label,action,id,disabled){return M.btn(label,'ml-'+action,id,Boolean(disabled),true);}
 function model(){return L.model(U.modelId||M.model&&M.model.id);}
 function currentId(){return M.model&&M.model.id||U.modelId;}
 function error(message){var el=document.getElementById('ml-error');if(el)el.textContent=message;else ui.toast(message,true);}
 function closeRefresh(){ui.closeDrawer();M.render();}
 function writable(){return !ui.isLocked()&&!M.historical&&(!M.model||M.model.state!=='已归档');}
 function dirty(id){return M.modelDrafts[id]&&M.modelDrafts[id].dirty;}
 function drawer(title,body,actions){ui.drawer(title,body+'<p id="ml-error" class="m-error" role="alert"></p><p class="m-local">浏览器中的静态示例；未提交后台、写入实物表或执行数据计算。</p>','<button data-close-drawer>关闭</button>'+(actions||''),true);M.lock();}
 function select(id,label,options,value){return '<label>'+e(label)+'<select id="ml-'+id+'" aria-label="'+e(label)+'" data-m-mutate>'+options.map(function(option){return '<option value="'+e(option[0])+'"'+(String(value)===String(option[0])?' selected':'')+'>'+e(option[1])+'</option>';}).join('')+'</select></label>';}
 function input(id,label,type,value){return '<label>'+e(label)+'<input id="ml-'+id+'" aria-label="'+e(label)+'" type="'+type+'" value="'+e(value)+'" data-m-mutate></label>';}
 function value(id){return document.getElementById('ml-'+id).value;}
 function revisionOptions(id){return (L.state.revisions[id]||[]).map(function(row){return [row.revision,'r'+row.revision+' · '+row.snapshot.name];});}
 function environmentField(){return select('env','部署环境',[['dev','验证环境'],['prod','生产环境（示例）']],U.environment);}
 U.summary=function(r){
  if(r.type==='维度')return '';
  var id=r.id,published=L.state.published[id],deploy=L.deployment(id,U.environment),job=L.job(id,U.environment),runs=(L.state.executions[id]||[]).filter(function(run){return !run.environment||run.environment===U.environment;}),last=runs[runs.length-1],success=runs.slice().reverse().find(function(run){return run.state==='SUCCEEDED'&&run.kind!=='TRIAL';});
  var cells=[['当前设计','r'+r.revision+(r.state==='草稿'?' · 草稿':''),'保存形成独立修订'],['已发布定义',published?'r'+published.modelRevision+(published.definitionStatus==='WITHDRAWN'?' · 已撤回':''):'尚未发布','发布不触发数据计算'],['已部署结构',deploy?'r'+deploy.modelRevision:'尚未部署',U.environment==='dev'?'验证环境':'生产环境'],['加工任务',job?'r'+job.modelRevision+' · '+text(job.state):'尚未部署','固定实现和目标结构'],['最近运行',last?text(last.state):'尚未运行',success?'最近成功 '+success.id:'尚无成功数据证据']];
  return '<section class="ml-summary" aria-label="模型独立状态"><h3>版本、结构与运行</h3><div class="ml-facts">'+cells.map(function(cell){return '<div class="ml-fact"><span>'+e(cell[0])+'</span><strong>'+e(cell[1])+'</strong><span>'+e(cell[2])+'</span></div>';}).join('')+'</div><p>当前设计、已发布定义、物理结构、加工任务和运行结果分别维护。编辑新草稿保留旧版本的部署与运行。</p><div class="ml-controls">'+button('版本与发布','versions',id,!writable())+button('结构部署','deploy',id,!writable()||dirty(id))+button('加工任务','job',id,!writable())+button('数据运行','runs',id,!writable())+M.btn('模块条件','ml-facts',id)+M.btn('切换环境','ml-env',id)+'</div></section>';
 };
 U.versions=function(id){
  U.modelId=id;var r=L.model(id),published=L.state.published[id],deploy=L.deployment(id,U.environment),job=L.job(id,U.environment),rows=(L.state.revisions[id]||[]).slice().reverse();
  drawer('模型版本与定义发布',M.kv([['模型',r.name],['当前设计','r'+r.revision],['当前发布',published?'r'+published.modelRevision+(published.definitionStatus==='WITHDRAWN'?' · 已撤回':''):'尚未发布']])+'<p>版本列表包含已保存但尚未部署的修订。定义发布只固定设计，不要求接入完成、质量通过或资产登记。</p>'+M.table(['设计修订','定义状态','部署与任务','保存时间','操作'],rows.map(function(row){var release=L.releaseRecord(id,row.revision);return ['r'+row.revision,release?(release.definitionStatus==='WITHDRAWN'?'已撤回定义':'已发布定义'):'已保存草稿',(deploy&&deploy.modelRevision===row.revision?'结构已部署 ':'')+(job&&job.modelRevision===row.revision?'任务 '+text(job.state):''),e(row.savedAt),M.btn('只读查看','ml-history',String(row.revision))+button('基于此版新建草稿','fork',String(row.revision),!writable()||dirty(id))];}))+M.panel('比较两个修订','<div class="ml-form">'+select('left','基准修订',revisionOptions(id),rows.length>1?rows[1].revision:r.revision)+select('right','对比修订',revisionOptions(id),r.revision)+'</div>'+M.btn('比较版本','ml-compare'))+'<div id="ml-diff"></div>',button('检查定义','validate',id,!writable()||dirty(id))+button('发布当前定义','publish',id,!writable()||dirty(id))+button('撤回当前发布','withdraw',id,!published||published.definitionStatus==='WITHDRAWN'||!writable()));
 };
 U.publish=async function(id){
  if(!writable()||dirty(id))return error('请先保存当前修改，再发布定义。');
  var message=await L.publishDefinition(id);if(message)return error(message);
  if(M.modelDrafts[id]){delete M.modelDrafts[id];M.openModel(id);}U.versions(id);ui.toast('已发布定义示例；未部署结构或启动计算');
 };
 U.deploy=function(id){
  U.modelId=id;var record=L.state.published[id],deploy=L.deployment(id,U.environment),before=deploy&&L.savedRevision(id,deploy.modelRevision),diff=record?L.structureDiff(before&&before.snapshot,record.modelSnapshot):[];
  drawer('部署模型结构',environmentField()+M.kv([['待部署定义',record?'r'+record.modelRevision:'尚未发布，请先发布定义'],['当前结构',deploy?'r'+deploy.modelRevision+' · '+deploy.relation:'尚未部署'],['目标标识',deploy?deploy.datasourceId+' / '+deploy.environment+' / '+deploy.relation:'部署后形成固定目标标识']])+select('owner','结构维护方',[['MODEL_DEPLOYED','建模维护结构'],['SOURCE_MANAGED','数据接入维护结构，建模只引用']],'MODEL_DEPLOYED')+M.panel('变更预览',M.table(['变更','字段','说明','风险'],diff.map(function(row){return [e(row.kind),e(row.name),e(row.detail),row.destructive?'需迁移，不在此覆盖':'可单独核对'];})))+'<p>本操作只处理结构，不扫描业务数据，不自动创建试算或加工运行。破坏性变化需要单独的迁移与切换方案。</p>'+M.btn('查看等待反馈','ml-deploy-wait',id),button('载入结构成功反馈','deploy-ok',id,!record||!writable())+button('载入结构失败反馈','deploy-fail',id,!record||!writable()));
 };
 U.job=function(id){
  U.modelId=id;var job=L.job(id,U.environment),deploy=L.deployment(id,U.environment);
  drawer('加工任务部署与启用',environmentField()+M.kv([['已部署结构',deploy?'r'+deploy.modelRevision+' · '+deploy.relation:'尚未部署'],['加工任务',job?job.id:'尚未部署'],['模型修订',job?'r'+job.modelRevision:'待选择'],['实现修订',job?'i'+job.implementationRevision:'待部署'],['任务状态',job?text(job.state):'尚未部署']])+'<p>沿用已保存的加工配置及其实现引用。部署和启用任务不会立即计算；新草稿不替换此任务固定的版本。</p>'+(job?'<p><a class="button" href="development-native.html?view=elt&modelId='+encodeURIComponent(id)+'&jobId='+encodeURIComponent(job.id)+'">在数据开发与运维中查看任务</a></p>':''),button('部署加工任务','job-deploy',id,!deploy||!writable())+button(job&&job.state==='ACTIVE'?'暂停任务':'启用任务','job-toggle',id,!job||!writable()));
 };
 U.runs=function(id){
  U.modelId=id;var job=L.job(id,U.environment),runs=(L.state.executions[id]||[]).filter(function(run){return !run.environment||run.environment===U.environment;}),last=runs[runs.length-1],success=runs.slice().reverse().find(function(run){return run.state==='SUCCEEDED'&&run.kind!=='TRIAL';});
  drawer('数据运行与历史',M.kv([['运行版本',job?'模型 r'+job.modelRevision+' / 实现 i'+job.implementationRevision:'尚未部署加工任务'],['任务状态',job?text(job.state):'尚未部署'],['最近一次尝试',last?last.id+' · '+text(last.state):'尚未运行'],['上一成功批次',success?success.id:'尚无成功数据证据']])+'<div class="ml-form">'+environmentField()+select('kind','运行方式',[['TRIAL','受控试算'],['INITIALIZE','首次装载'],['INCREMENTAL','增量更新'],['BACKFILL','历史补数']],'TRIAL')+input('from','开始日期','date','2026-11-01')+input('to','结束日期','date','2026-11-02')+input('rows','最大扫描行数','number','100000')+input('timeout','超时秒数','number','300')+'</div><p>按已部署版本生成计划，单任务并发为1。返回行数不能代替扫描预算；正式执行器必须校验分区裁剪、扫描估算和超时。</p><label><input type="checkbox" id="ml-initialize" data-m-mutate> 我已核对首次装载范围和目标写入方式</label><p>'+button('生成运行计划','run-create',id,!job||job.state!=='ACTIVE'||!writable())+'</p>'+M.table(['运行编号','方式 / 版本','范围','状态','预算','操作'],runs.slice().reverse().map(function(run){return [e(run.id),e((run.kind?text(run.kind):'历史执行')+' · r'+run.modelRevision),e(rangeText(run)),e(text(run.state)),run.maxRows?run.maxRows+'行 / '+run.timeout+'秒':'历史记录未登记预算',M.btn('详情','ml-run-detail',run.id)];})),M.btn('查看模块条件','ml-facts',id));
 };
 U.runDetail=function(id,runId){
  U.modelId=id;var run=(L.state.executions[id]||[]).find(function(row){return row.id===runId;});if(!run)return;
  var active=['QUEUED','WAITING_INPUT','RUNNING'].indexOf(run.state)>=0;
  drawer('运行计划与结果',M.kv([['运行编号',run.id],['运行方式',run.kind?text(run.kind):'历史执行'],['模型 / 任务','r'+run.modelRevision+' / '+run.jobId],['目标结构',run.targetId],['范围',rangeText(run)],['扫描预算',run.maxRows?run.maxRows+'行；超时 '+run.timeout+'秒；并发 '+run.concurrency:'历史记录未登记预算'],['状态',text(run.state)],['说明',run.message]])+'<p>试算不替换生产数据批次。失败或取消保留上一成功批次；质量和资产反馈另行记录。</p><p><a class="button" href="development-native.html?view=instances&modelId='+encodeURIComponent(id)+'&runId='+encodeURIComponent(run.id)+'">在任务实例监控中查看</a></p>',button('载入成功反馈','run-success',run.id,!active||!writable())+button('载入失败反馈','run-fail',run.id,!active||!writable())+button('取消本次运行','run-cancel',run.id,!active||!writable()));
 };
 U.facts=function(id){
  U.modelId=id;var facts=L.facts(id);
  drawer('模块条件与本模块判断',M.kv([['状态观测时间',facts.observedAt],['输入数据',text(facts.input)],['质量检查',text(facts.quality)],['资产登记',text(facts.catalog)]])+M.table(['本模块操作','判断条件','当前影响'],[['定义发布','已保存、字段与标准引用有效','输入、质量和资产状态不阻断定义发布'],['结构部署','已发布定义、唯一维护方、目标权限与结构差异','不等待业务数据装载'],['数据运行','已部署任务和结构、指定输入范围就绪',facts.input==='READY'?'可生成运行计划':'仅本次运行等待，不锁定模型'],['对外资产发布','由资产模块核对质量、密级和授权策略','质量失败不能改写建模或接入成功事实']])+M.panel('静态条件示例','<p>以下控件只切换浏览器示例，不修改其他模块的真实状态。</p><div class="ml-form">'+select('input','输入数据反馈',[['READY','已就绪'],['WAITING','等待数据'],['UNAVAILABLE','状态暂不可用']],facts.input)+select('quality','质量反馈',[['NOT_RUN','尚未检查'],['PASSED','通过反馈'],['FAILED','失败反馈'],['UNAVAILABLE','状态暂不可用']],facts.quality)+select('catalog','资产反馈',[['NOT_REGISTERED','尚未登记'],['REGISTERED','已登记'],['FAILED','失败反馈']],facts.catalog)+'</div>')+'<p><a href="sources.html">查看数据集成</a> · <a href="governance-native.html?view=quality-run-records">查看质量检测</a> · <a href="governance-native.html?view=search">查看数据资产</a></p>',button('应用示例条件','facts-save',id,!writable()));
 };
 M.actions['ml-versions']=U.versions;M.actions['model-versions']=U.versions;
 M.actions['ml-publish']=U.publish;
 M.actions['ml-withdraw']=function(id){if(!writable())return;var record=L.state.published[id];if(!window.confirm('撤回r'+record.modelRevision+'定义后不能用于新的部署。已有任务与数据保留，确认撤回此静态示例？'))return;var message=L.withdrawDefinition(id,record.modelRevision);if(message)return error(message);M.render();U.versions(id);};
 M.actions['ml-validate']=function(id){var issues=L.definitionIssues(L.model(id));error(issues.length?issues.join(' '):'本地定义检查通过；未连接来源、执行加工编译或扫描数据。');};
 M.actions['ml-compare']=function(){var left=L.savedRevision(U.modelId,value('left')),right=L.savedRevision(U.modelId,value('right')),diff=L.structureDiff(left.snapshot,right.snapshot);document.getElementById('ml-diff').innerHTML=M.panel('r'+left.revision+' 与 r'+right.revision+' 的差异',diff.length?M.table(['变更','对象','说明','结构风险'],diff.map(function(row){return [e(row.kind),e(row.name),e(row.detail),row.destructive?'需迁移评估':'不涉及破坏性结构变化'];})):'<p>两个修订的已比较字段与配置一致。</p>');};
 M.actions['ml-history']=function(revision){var row=L.savedRevision(U.modelId,revision);if(!row)return;ui.closeDrawer();M.openModel(U.modelId);M.historical=true;M.model=L.copy(row.snapshot);M.step='design';M.workbench();};
 M.actions['ml-fork']=function(revision){if(!writable()||dirty(U.modelId))return;var message=L.forkRevision(U.modelId,revision);if(message)return error(message);delete M.modelDrafts[U.modelId];ui.closeDrawer();M.openModel(U.modelId);ui.toast('已基于历史版本创建新草稿；现有部署和任务保留');};
 M.actions['ml-deploy']=U.deploy;M.actions['ml-job']=U.job;M.actions['ml-runs']=U.runs;M.actions['ml-facts']=U.facts;
 M.actions['ml-env']=function(id){U.modelId=id;drawer('选择查看环境',environmentField(),M.btn('切换查看环境','ml-env-apply',id));};
 M.actions['ml-env-apply']=function(){U.environment=value('env');closeRefresh();};
 function deploymentFeedback(id,mode){if(!writable())return;U.environment=value('env');var message=L.deployStructure(id,U.environment,value('owner'),mode);if(message)return error(message);M.render();U.deploy(id);ui.toast('结构部署成功反馈；没有生成数据运行');}
 M.actions['ml-deploy-ok']=function(id){deploymentFeedback(id,'ready');};M.actions['ml-deploy-fail']=function(id){deploymentFeedback(id,'failed');};
 M.actions['ml-deploy-wait']=function(){error('结构部署等待反馈：原定义、原结构和原任务保持原样，本示例未提交后台。');};
 M.actions['ml-job-deploy']=function(id){if(!writable())return;U.environment=value('env');var message=L.deployJob(id,U.environment);if(message)return error(message);M.render();U.job(id);};
 M.actions['ml-job-toggle']=function(id){if(!writable())return;U.environment=value('env');var job=L.job(id,U.environment),message=L.setJobState(id,U.environment,job&&job.state!=='ACTIVE');if(message)return error(message);M.render();U.job(id);};
 M.actions['ml-run-create']=function(id){if(!writable())return;U.environment=value('env');var result=L.createRun(id,{environment:U.environment,kind:value('kind'),from:value('from'),to:value('to'),maxRows:Number(value('rows')),timeout:Number(value('timeout')),confirmed:document.getElementById('ml-initialize').checked});if(result.error)return error(result.error);M.render();U.runDetail(id,result.run.id);};
 M.actions['ml-run-detail']=function(runId){U.runDetail(U.modelId,runId);};
 [['run-success','SUCCEEDED'],['run-fail','FAILED'],['run-cancel','CANCELLED']].forEach(function(pair){M.actions['ml-'+pair[0]]=function(runId){if(!writable())return;var message=L.finishRun(U.modelId,runId,pair[1]);if(message)return error(message);M.render();U.runDetail(U.modelId,runId);};});
 M.actions['ml-facts-save']=function(id){if(!writable())return;L.setFacts(id,{input:value('input'),quality:value('quality'),catalog:value('catalog')});M.render();U.facts(id);};
 U.deliveryDialog=function(kind,ids){
  U.kind=kind;U.ids=ids;var release=kind==='release';
  drawer(release?'发布模型定义':'部署模型结构',M.table(['模型','当前设计','已发布定义','操作范围'],ids.map(function(id){var r=L.model(id),record=L.state.published[id];return [e(r.name),'r'+r.revision,record?'r'+record.modelRevision:'尚未发布',release?'只固定定义':'只部署已发布版本的结构'];}))+(!release?'<p>验证环境；由建模维护结构。缺失上游不会自动一并计算。需要选择环境和结构维护方时使用工作台的“结构部署”。</p>':'<p>不等待接入、质量或资产，不部署结构，不启动加工任务或数据计算。</p>'),button(release?'发布定义示例':'载入结构成功反馈','delivery-result','',!writable()));
 };
 M.actions['ml-delivery-result']=async function(){
  if(!writable()||U.busy)return;U.busy=true;
  try{
   var messages=[];
   for(var i=0;i<U.ids.length;i++){var id=U.ids[i],message=dirty(id)?'请先保存当前修改。':U.kind==='release'?await L.publishDefinition(id):L.deployStructure(id,'dev','MODEL_DEPLOYED','ready');if(message)messages.push(L.model(id).name+'：'+message);else if(M.modelDrafts[id]){delete M.modelDrafts[id];if(M.model&&M.model.id===id)M.openModel(id);}}
   if(messages.length)return error(messages.join(' '));closeRefresh();ui.toast(U.kind==='release'?'定义发布成功反馈；没有启动计算':'结构部署成功反馈；没有启动计算');
  }finally{U.busy=false;}
 };
 // Existing action entry remains available; its behavior is the explicit, bounded operation above.
 M.actions['delivery-result']=M.actions['ml-delivery-result'];
 M.actions['delivery-wait']=function(){error('等待反馈仅影响当前操作，模型设计、已部署结构和已有成功运行保持原样。');};
 M.actions['delivery-failure']=function(){error('操作失败反馈；已有发布、部署及上一成功批次保持原样。');};
 document.addEventListener('change',function(event){if(event.target.id!=='ml-env')return;var env=event.target.value;if(env===U.environment)return;U.environment=env;var title=document.querySelector('[role="dialog"] h2');if(title&&title.textContent.indexOf('加工任务')>=0)U.job(U.modelId);else if(title&&title.textContent.indexOf('模型结构')>=0)U.deploy(U.modelId);else if(title&&title.textContent.indexOf('数据运行')>=0)U.runs(U.modelId);});
 document.addEventListener('DOMContentLoaded',function(){L.ready.then(function(){if(M.view==='dimensions-workbench')M.render();});});
}());
