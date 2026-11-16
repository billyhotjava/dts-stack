(function () {
  'use strict';
  var ui=window.DTS_UI,e=ui.escape,D=window.DTS_D;
  var scenarios=[['success','成功'],['failure','执行失败'],['timeout','超时'],['cancel','取消'],['unavailable','执行服务不可用']];
  var settings={scenario:'success',parameters:'{"business_month":"2026-11"}',timeout:'300',profile:'隔离 Python 工作进程'};
  function select(name,label,options,value){return '<label>'+label+'<select data-etl-setting="'+name+'" aria-label="'+label+'" data-d-mutate>'+options.map(function(p){return '<option value="'+e(p[0])+'"'+(p[0]===value?' selected':'')+'>'+e(p[1])+'</option>';}).join('')+'</select></label>';}
  function controls(){return '<section class="card etl-runtime" id="etl-script-runtime"><h2>运行参数与结果核对</h2><p class="etl-caption">以下均为本地场景。运行固定到已保存版本与本次参数，不解释脚本文本；Python / Spark 服务尚未连接；Scala / R 的执行支持待确认。</p><div class="etl-settings">'+
    select('profile','执行环境',[['隔离 Python 工作进程','隔离 Python 工作进程'],['Spark 计算队列','Spark 计算队列']],settings.profile)+
    '<label>超时秒数<input type="number" min="1" max="3600" step="1" data-etl-setting="timeout" aria-label="超时秒数" value="'+e(settings.timeout)+'" data-d-mutate></label>'+select('scenario','结果场景',scenarios,settings.scenario)+
    '<label>运行参数（JSON 对象）<input data-etl-setting="parameters" aria-label="运行参数（JSON 对象）" value="'+e(settings.parameters)+'" data-d-mutate></label></div><p class="etl-caption">参数随本次运行固定。每次只演示一次尝试；重试需另行触发，取消或失败不更改脚本版本。</p><p id="etl-script-error" class="etl-error" role="alert"></p></section>';}
  function validate(){
    var timeout=Number(settings.timeout),error='';
    if(!Number.isInteger(timeout)||timeout<1||timeout>3600)error='超时秒数须为 1～3600 的整数。';
    if(!error){
      // This is the input boundary: malformed JSON is presented as a field error.
      try { var parameters=JSON.parse(settings.parameters);if(!parameters||Array.isArray(parameters)||typeof parameters!=='object')error='运行参数必须是 JSON 对象。'; }
      catch(err){if(!(err instanceof SyntaxError))throw err;error='运行参数不是有效 JSON，请检查后重试，当前输入保留。';}
    }
    document.querySelector('#etl-script-error').textContent=error;return !error;
  }
  function finish(run,scenario){
    run.state=({success:'成功（固定示例）',failure:'失败（固定示例）',timeout:'超时（固定示例）',cancel:'已取消（固定示例）',unavailable:'不可用（固定示例，未提交）'})[scenario];
    run.outcome=scenario;run.message=({success:'固定结果：输入 6 条，输出 6 条；实际写入未发生。',failure:'固定错误：第 4 行金额转换失败；输入和已保存版本保留。',timeout:'达到本次超时预算，示例任务已停止；写入结果未确认，不能判成功。',cancel:'用户取消示例，显示已终止；没有真实取消请求或业务写入。',unavailable:'执行服务连接不可用，本次未提交；输入输出数量未知。'})[scenario];
  }
  function details(run){return '<div class="notice warn">本地固定场景，不是 Python / Spark 执行证据。</div><dl class="kv"><dt>运行编号</dt><dd>'+e(run.id)+'</dd><dt>固定版本</dt><dd>v'+run.version+'</dd><dt>状态</dt><dd>'+e(run.state)+'</dd><dt>执行环境</dt><dd>'+e(run.profile||'未提供')+'</dd><dt>超时预算</dt><dd>'+e(run.timeout?run.timeout+' 秒':'未提供')+'</dd><dt>运行参数</dt><dd>'+e(run.parameters||'未提供')+'</dd><dt>尝试次数</dt><dd>1（样例）</dd></dl><pre class="etl-code">'+e('运行：'+run.id+'\n固定版本：v'+run.version+'\n状态：'+run.state+'\n'+(run.message||'未提交计算任务，无真实日志。'))+'</pre>'+(run.outcome==='success'?'<div class="table-wrap"><table class="etl-table"><thead><tr><th>样例输出</th><th>金额</th></tr></thead><tbody><tr><td>DEMO-001</td><td>1300.00</td></tr><tr><td>其余 5 条</td><td>固定结果摘要</td></tr></tbody></table></div>':'')+'<p class="etl-caption">版本内容与参数在创建本次运行时固定；后续编辑不改变本条记录。</p>';}
  document.addEventListener('input',function(event){var name=event.target.dataset.etlSetting;if(name)settings[name]=event.target.value;});
  document.addEventListener('change',function(event){var name=event.target.dataset.etlSetting;if(name)settings[name]=event.target.value;});
  if(D){
    var originalScripts=D.scripts,originalElt=D.elt;
    D.scripts=function(){originalScripts();if(D.scriptId){document.querySelector('#d-script-code').closest('section').insertAdjacentHTML('afterend',controls());D.lock();}};
    D.actions['script-run']=function(){
      if(!validate())return;var script=D.data.scripts.find(function(r){return r.id===D.scriptId;});
      if((script.type==='Spark')!==(settings.profile==='Spark 计算队列')){document.querySelector('#etl-script-error').textContent='执行环境与脚本类型不匹配，请选择相应的 Python 或 Spark 环境。';return;}
      var run={id:'DEMO_EXEC_'+Date.now(),scriptId:script.id,version:script.version,code:script.code,state:'等待（示例，未提交）',scenario:settings.scenario,parameters:settings.parameters,timeout:settings.timeout,profile:settings.profile};
      D.data.scriptRuns.unshift(run);D.scripts();ui.toast('已固定保存版本 v'+run.version+' 与参数，查看日志可展开所选结果场景；未提交真实任务。');
    };
    D.actions['script-log']=function(id){var run=D.data.scriptRuns.find(function(r){return r.id===id;});ui.drawer('运行日志 · '+run.id,details(run),'<button data-close-drawer>关闭</button>'+D.btn('展开所选结果场景','etl-script-result',id,false,true)+D.btn('查看失败示例','script-failure',id,false,true),true);D.lock();};
    D.actions['etl-script-result']=function(id){var run=D.data.scriptRuns.find(function(r){return r.id===id;});finish(run,run.scenario||'unavailable');ui.closeDrawer();D.scripts();D.actions['script-log'](id);};
    D.actions['script-failure']=function(id){var run=D.data.scriptRuns.find(function(r){return r.id===id;});finish(run,'failure');ui.closeDrawer();D.scripts();ui.toast(run.message,true);};
    var originalOpen=D.actions['script-open'];D.actions['script-open']=function(id){var script=D.data.scripts.find(function(r){return r.id===id;});settings.profile=script.type==='Spark'?'Spark 计算队列':'隔离 Python 工作进程';originalOpen(id);};
    var eltScenario='failure';
    function eltPanel(){
      var current=({normal:['成功','批次 B-11014 · 已提交 6 条','2026-11-14 09:00','已确认覆盖'],failure:['失败 · 连接中断','批次 B-11013 · 已提交 6 条','2026-11-13 09:00','已确认覆盖'],zero:['成功 · 0 条','批次 B-11014-Z · 已提交 0 条','2026-11-14 09:00','已确认覆盖'],unknown:['成功 · 覆盖待确认','批次 B-11014-U · 数量未知','未提供','未知，需核对'],unavailable:['不可用 · 接入服务未响应','未读取，不能推断无批次','未读取','未知，需核对'],quality:['成功','批次 B-11014 · 已提交 6 条','2026-11-14 09:00','已确认覆盖']})[eltScenario];
      return '<section class="card etl-runtime" id="etl-module-facts"><div class="card-header"><h2>各环节状态与输入就绪性</h2><span class="status">独立场景示例</span></div><p class="etl-caption">本节用于评审状态边界，独立于原有总览固定快照。接入负责提交批次；模型分别维护结构部署、加工运行和质量结果。</p>'+select('eltScenario','接入场景',[['normal','接入成功'],['failure','最近失败 · 保留上次提交'],['zero','成功但零行'],['unknown','覆盖范围未知'],['unavailable','接入服务不可用'],['quality','质量检查失败']],eltScenario)+
      '<div class="etl-facts"><div><small>最近接入尝试</small><strong>'+e(current[0])+'</strong><span>不覆盖上次已提交批次</span></div><div><small>上次已提交批次</small><strong>'+e(current[1])+'</strong><span>提交时间：'+e(current[2])+'</span></div><div><small>输入覆盖</small><strong>'+e(current[3])+'</strong><span>零行可为正常结果；未知不等于空</span></div><div><small>目标结构与草稿</small><strong>部署 r2 · 草稿 r3</strong><span>编辑草稿不撤销已部署目标</span></div></div>'+D.table(['环节','当前状态（样例）','独立判断依据','操作'],[
      ['数据接入',e(current[0]),'已提交批次与覆盖范围','<a href="sources.html">查看接入</a>'],
      ['结构部署','r2 已部署','当前草稿 r3 尚未部署','<a href="modeling-native.html?view=dimensions-workbench">打开模型工作台</a>'],
      ['加工运行','最近一次运行成功','固定输入批次 B-11013，与最近接入尝试分开记录',D.btn('查看加工实例','goto','instances')],
      ['质量检查',eltScenario==='quality'?'失败 · 金额完整性未通过':'未检查','按具体加工运行判断，不回写接入提交状态','<a href="quality-tasks.html">查看质量任务</a>'],
      ['资产登记','已登记 · 质量另行确认','登记结果不等同于加工与质量通过','<a href="assets.html">查看资产</a>']])+ 
      '<details><summary>目标表维护责任</summary><p>ods_demo_business 由接入维护；dwd_demo_business 由模型部署维护。同一张表确定一个结构维护方，接入写数与模型结构变更需单独核对。以上是职责提案，不是已生效的权限规则。</p></details></section>';
    }
    D.elt=function(){originalElt();document.querySelector('.business-view').insertAdjacentHTML('afterbegin',eltPanel());D.lock();};
    document.addEventListener('change',function(event){if(event.target.dataset.etlSetting==='eltScenario'){eltScenario=event.target.value;D.elt();}});
  } else if(document.querySelector('#script-editor')) {
    var input=document.querySelector('#script-editor'),version=3,saved=input.value,runs=[];
    var section=document.createElement('div');section.innerHTML=controls();input.after(section);
    var saveButton=document.querySelector('[data-open="script-version"]');saveButton.removeAttribute('data-open');saveButton.dataset.etlScriptSave='true';saveButton.disabled=ui.isLocked();
    document.addEventListener('click',function(event){if(!event.target.closest('[data-etl-script-save]')||ui.isLocked())return;if(!input.value.trim())return ui.toast('脚本内容不能为空',true);version++;saved=input.value;var selectVersion=document.querySelector('[aria-label="脚本版本"]');selectVersion.innerHTML='<option>v'+version+' 已保存（本页内存）</option>';ui.toast('已保存本地版本 v'+version+'，刷新后恢复。');});
    document.addEventListener('change',function(event){if(event.target.id==='review-state')saveButton.disabled=ui.isLocked();});
    window.DTS_ETL_SCRIPT_RUN=function(){if(!validate())return;if((document.querySelector('[aria-label="脚本类型"]').value==='Spark')!==(settings.profile==='Spark 计算队列')){document.querySelector('#etl-script-error').textContent='执行环境与脚本类型不匹配，请选择对应环境。';return;}var run={id:'DEMO_SCRIPT_'+(runs.length+1),version:version,code:saved,parameters:settings.parameters,timeout:settings.timeout,profile:settings.profile};finish(run,settings.scenario);runs.unshift(run);document.querySelector('#script-result').innerHTML='<p role="status">'+e(run.state)+' · 固定版本 v'+version+'；编辑区未保存内容未参与运行。本页已有 '+runs.length+' 条样例记录。</p>';ui.drawer('脚本运行结果示例',details(run),null,true);};
  }
}());
