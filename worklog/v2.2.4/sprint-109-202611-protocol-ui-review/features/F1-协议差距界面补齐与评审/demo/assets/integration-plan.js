(function(){
  'use strict';
  var a=window.DTS_I;if(!a)return;var d=a.data,e=a.e,ui=window.DTS_UI,w;
  a.paymentWizard=function(){return w;};
  function task(id){return d.tasks.find(function(t){return t.id===id;});}
  function kind(){return ['database','api','file'].indexOf(a.params.get('kind'))>=0?a.params.get('kind'):'database';}
  function collect(){var form=document.querySelector('#i-plan-form');if(!form)return;form.querySelectorAll('[name]').forEach(function(input){if(input.type!=='file')w[input.name]=input.type==='checkbox'?input.checked:input.value.trim();});}
  function input(name,label,type,value,required){return a.field(name,label,value===undefined?w[name]:value,type,{required:required});}
  function select(name,label,options,required){return a.field(name,label,options,'select',{value:w[name],required:required});}
  function safeApiPath(value){
    if(!value||value.charAt(0)!=='/'||value.indexOf('//')===0||value.indexOf('#')>=0||value.indexOf('://')>=0)return 'API 资源路径必须是站内相对路径。';
    var url;try{url=new URL(value,'https://dts.invalid');}catch(cause){return 'API 资源路径格式无效。';}
    var invalid=false;url.searchParams.forEach(function(v,key){if(/pass(?:word|wd)?|secret|token|authorization|credential|api[-_]?key|access[-_]?key/i.test(key))invalid=true;});
    return invalid?'API 资源路径不能包含凭据参数，请在托管连接中配置认证信息。':'';
  }
  function sourceStep(){
    var links='<div class="toolbar"><a class="button" href="connections.html">管理连接</a><a class="button" href="connections.html?create=1">新建连接</a></div>';
    if(w.kind!=='file')return '<h2>'+(w.kind==='api'?'选择 API 连接':'选择数据库连接')+'</h2><p class="small muted">连接凭据由平台托管，任务只引用连接。</p>'+links+'<div class="form-grid">'+input('name','任务名称','text',undefined,true)+select('source',w.kind==='api'?'API 连接':'源连接',[['','请选择']].concat(d.connections.filter(function(c){return c.kind===w.kind&&!c.managed;}).map(function(c){return [c.id,c.name+' · '+c.type];})),true)+input('description','用途说明','textarea')+'</div>';
    if(w.fundingBatchId)return window.DTS_FUNDING_PLAN.sourceStep(w,a);
    var use='<label>文件用途<select name="paymentMode"><option value="generic"'+(w.paymentMode!=='payment'?' selected':'')+'>通用文件示例</option><option value="payment"'+(w.paymentMode==='payment'?' selected':'')+'>项目付款台账（实际本地预览）</option></select></label>';if(w.paymentMode==='payment')return use+window.DTS_PAYMENT_FLOW.fileSource(w,a);
    return use+'<h2>文件来源与密级</h2><div class="form-grid">'+input('name','任务名称','text',undefined,true)+select('classification','数据密级',[['公开','公开'],['内部','内部'],['秘密','秘密（高于示例人员密级）',true],['机密','机密（高于示例人员密级）',true]],true)+input('description','用途说明','textarea')+'</div><p class="small muted">示例角色上限：内部。真实准入、加密存储和内容解析未执行。</p><div class="upload-box"><strong>选择 Excel/CSV 文件并展示解析示例</strong>'+a.field('file','选择文件','','file',{accept:'.csv,.xls,.xlsx',required:!w.fileName})+'<span id="i-file-name">'+e(w.fileName||'尚未选择文件')+'</span><button type="button" data-i-action="plan-file-preview" data-i-mutate>上传并解析（示例）</button></div><div id="i-file-preview">'+(w.parsed?'<p class="notice ok">固定解析示例已展示；未读取或上传所选文件。</p>'+select('sheet','工作表',['示例 Sheet1','示例 Sheet2']):'')+'</div>';
  }
  function mapping(){
    if(w.fundingBatchId)return window.DTS_FUNDING_PLAN.mapping(w,a);if(w.paymentMode==='payment')return window.DTS_PAYMENT_FLOW.fileMapping(w,a);
    var rows=['文件字段','字段名称','字段类型','字段描述','映射状态','字段密级','1','2'];
    return '<h3>字段映射与数据预览</h3><p class="small muted">每个文件列横向展示配置和固定样例数据，不读取所选文件。字段密级继承所选数据密级。</p><button type="button" data-i-action="plan-fill-columns"'+(w.structure==='reference_existing'||w.append==='model'?'':' disabled')+'>按顺序填充未匹配字段</button><div class="table-wrap"><table class="i-mapping"><thead><tr><th></th><th>第 1 列</th><th>第 2 列</th></tr></thead><tbody>'+rows.map(function(label,index){return '<tr><th>'+label+'</th>'+[0,1].map(function(i){var value=i?'amount':'business_code';if(index===0)return '<td>'+value+'</td>';if(index===1)return '<td><input required aria-label="第 '+(i+1)+' 列字段名称" name="column'+i+'" value="'+e(w['column'+i])+'"></td>';if(index===2)return '<td><input aria-label="第 '+(i+1)+' 列字段类型" name="type'+i+'" value="'+e(w['type'+i])+'"'+(w.append==='model'?' disabled data-i-fixed="true"':'')+'></td>';if(index===3)return '<td><input aria-label="第 '+(i+1)+' 列字段描述" name="description'+i+'" value="'+e(w['description'+i]||'')+'"></td>';if(index===4)return '<td>待确认（示例）</td>';if(index===5)return '<td><span class="level">'+e(w.classification)+'</span></td>';return '<td>'+((i?['1200.50','250.00']:['DEMO-001','DEMO-002'])[index-6])+'</td>';}).join('')+'</tr>';}).join('')+'</tbody></table></div>';
  }
  function fileResource(){
    var loadMode=w.fileLoadMode==='append'?'append':'replace',loadHelp=loadMode==='append'?'保留本任务以前导入的文件，只新增本次文件数据；同一文件重新执行时按文件哈希替换其上次写入行。':'每次执行后，本任务以前导入的数据由本次文件替换；其他任务写入同表的数据不受影响。';
    var body=select('append','写入目标',[['new','新建目标表'],['model','追加写入已有模型表']]);
    if(w.append==='model')body+=select('model','模型表',[['','请选择'],['demo_order','示例订单模型 · public.dwd_project_payment'],['archived','示例已归档模型（不可写入）']],true)+select('fileLoadMode','写入模式',[['replace','替换本任务批次（默认）'],['append','追加保留历史文件']]);
    else body+=select('target','目标数据源',[['lake','示例默认数据湖（推荐）']],true)+select('structure','字段结构定义',[['manual','自行编辑'],['reference_existing','引用已有表结构']])+(w.structure==='reference_existing'?select('reference','结构模板表',[['','请选择'],['public.demo_template','public.demo_template']],true):'')+select('landing','落地方式',w.structure==='reference_existing'?[['create_new','新建目标表'],['recreate_existing','全量重建原表']]:[['create_new','新建目标表']])+(w.landing==='recreate_existing'?'':select('fileLoadMode','写入模式',[['replace','替换本任务批次（默认）'],['append','追加保留历史文件']]))+a.field('targetTable','完整目标表名',w.targetTable,'text',{required:true,disabled:w.landing==='recreate_existing'})+(w.landing==='recreate_existing'?'<p class="notice bad">全量重建会删除原表，真实执行写入失败后不会自动恢复。此处只评审确认流程，不执行任何操作。</p>'+input('recreateConfirmed','我已确认全量重建原表','checkbox'):'')+input('autoId','自动增加主键','checkbox');
    return '<h2>定义文件落地结构</h2><div class="form-grid">'+body+'</div>'+(w.landing==='recreate_existing'?'':'<p class="small muted">'+e(loadHelp)+'</p>')+mapping()+'<div class="toolbar"><a href="file-import.html">查看 JSON、日志与字段映射补充提案</a></div>';
  }
  function resourceStep(){
    if(w.kind==='file')return fileResource();
    if(w.kind==='database')return '<h2>确定源表范围</h2><div class="form-grid">'+input('sourceSystem','来源系统标识')+input('schema','Schema')+input('pattern','表名筛选')+select('selection','资源范围',[['all','全部表'],['manual','手动选择']])+input('prefix','ODS 表前缀')+'</div><button type="button" data-i-action="plan-discover" data-i-mutate>发现源表（示例）</button><div id="i-discovered">'+discovered()+'</div>';
    return '<h2>定义 API 资源</h2><div class="form-grid">'+input('sourceSystem','来源系统标识')+input('resourceId','资源标识')+input('displayName','显示名称')+select('method','请求方法',['GET','POST','PUT','PATCH'],true)+input('path','资源路径','text',undefined,true)+input('recordPath','记录路径')+input('pageParam','页码参数')+input('sizeParam','每页数量参数')+input('pageSize','每页数量','number')+input('cursorField','响应游标字段')+input('cursorParam','请求参数名')+'</div><button type="button" data-i-action="plan-api-preview" data-i-mutate>测试并预览小样本</button><div id="i-api-preview">'+(w.apiPreview?'<p class="notice warn">固定小样本示例；未请求所选 API。</p>'+a.table(['business_code','amount'],[['DEMO-001','1200.50']]):'')+'</div>';
  }
  function discovered(){return w.discovered?'<p class="small muted">以下为固定源表目录示例，并非实际发现结果。</p><div class="table-wrap"><table><thead><tr><th>选择</th><th>Schema</th><th>表</th><th>表别名（源表注释）</th></tr></thead><tbody>'+['project_payment','demo_archive'].map(function(t,i){return '<tr><td><input type="checkbox" aria-label="选择 '+t+'" name="table'+i+'"'+(w['table'+i]?' checked':'')+(w.selection!=='manual'?' disabled':'')+'></td><td>public</td><td>'+t+'</td><td>项目付款台账</td></tr>';}).join('')+'</tbody></table></div>':'<p class="review-empty">尚未发现源表</p>';}
  function landingStep(){
    var body=w.kind==='file'?'<p class="notice">文件按全量导入；质量检测为可选项，不代替数据密级确认。</p>':select('target','目标数据源',[['lake','示例默认数据湖（推荐）']],true)+select('sync','同步模式',['全量同步','增量同步']);
    if(w.kind!=='file'&&w.sync==='增量同步')body+=input('incrementalColumn','增量列','text',undefined,true)+select('incrementalType','增量类型',['datetime','number','string'])+input('watermark','初始水位');
    body+=select('schedule','调度策略',['手动触发','固定间隔','Cron'])+(w.schedule==='固定间隔'?input('interval','间隔分钟','number',undefined,true):w.schedule==='Cron'?input('cron','Cron 表达式','text',undefined,true):'')+input('airflow','启用调度编排','checkbox');
    var source=d.connections.find(function(c){return c.id===w.source;}),resource=w.kind==='file'?w.fileName:w.kind==='api'?w.method+' '+w.path:w.selection==='all'?'全部表':(w.table0?'project_payment ':'')+(w.table1?'demo_archive':''),fileModeLabel=w.landing==='recreate_existing'?'全量重建原表':w.fileLoadMode==='append'?'追加保留历史文件':'替换本任务批次';
    return '<h2>落地策略</h2><div class="form-grid">'+body+'</div><h2>确认接入计划</h2>'+a.kv([['任务',w.name],['方式',d.views[w.kind][0]],['来源',w.kind==='file'?w.fileName:source?source.name:'未选择'],['资源',resource],['目标','示例默认数据湖'],['目标表',w.append==='model'?'public.dwd_project_payment':w.targetTable||'按源表和前缀生成'],['调度',w.schedule],['同步',w.kind==='file'?'全量导入（'+fileModeLabel+'）':w.sync],['提交后','仅保存并更新本地示例状态，不执行任务或写入后台']])+a.notice;
  }
  function renderWizard(){
    var fundingId=a.params.get('fundingBatch'),fundingIntake=fundingId&&window.DTS_FUNDING_PLAN.state.intakes[fundingId];if(fundingIntake&&!a.params.get('editId'))a.params.set('editId',fundingIntake.taskId);
    var editing=task(a.params.get('editId')),key=(a.params.get('editId')||'new')+':'+kind()+':'+(fundingId||'');
    if(!w||w.key!==key){w=Object.assign({key:key,kind:kind(),step:0,name:'',source:'',description:'',classification:'内部',selection:'all',schema:'public',prefix:'ods_',method:'GET',path:'',recordPath:'',pageSize:'100',append:'new',structure:'manual',landing:'create_new',fileLoadMode:'replace',target:'lake',targetTable:a.params.get('payment')==='1'?'public.ods_project_payment':'public.ods_demo_import',autoId:true,paymentMode:a.params.get('payment')==='1'?'payment':'generic',paymentSheet:0,readToken:0,column0:'business_code',column1:'amount',type0:'varchar(64)',type1:'numeric(18,2)',sync:'全量同步',schedule:'手动触发',interval:'60',airflow:true},editing?{name:editing.name,source:editing.source,description:editing.description,sync:editing.sync,schedule:editing.schedule,targetTable:editing.target,fileName:editing.kind==='file'?editing.resource:'',parsed:editing.kind==='file',path:editing.kind==='api'?editing.resource:'',fileClassification:editing.classification}:{},editing&&editing.plan?editing.plan:{},{key:key,kind:kind(),step:0});}
    if(fundingId||w.fundingBatchId){var fundingError=window.DTS_FUNDING_PLAN.seedWizard(w,fundingId||w.fundingBatchId);if(fundingError)return a.setPage('资金计划来源不可用',fundingError,'<a class="button" href="fill-summary.html">返回填报汇总</a>',a.panel('来源未匹配','<p>'+e(fundingError)+'</p>'),d.views.file[1]);}
    if(editing&&editing.lifecycle==='已删除')return a.setPage('无法编辑当前任务','已删除任务保持只读。','<button data-i-action="plan-back">返回列表</button>',a.panel('任务不可维护','<p>已删除计划不能继续编辑。</p>'),d.views[w.kind][1]);
    a.setPage((editing?'编辑':'新建')+' '+d.views[w.kind][0]+'计划','入口类型固定，按来源连接、资源定义、落地策略三步配置。','<button data-i-action="plan-back">返回列表</button>','<div class="i-context"><span class="status">'+e(d.views[w.kind][0])+'</span><span>连接凭据由平台托管</span></div><section class="card"><div class="steps">'+['来源连接','资源定义','落地策略'].map(function(t,i){return '<div class="step '+(i===w.step?'active':i<w.step?'done':'')+'"><span class="number">'+(i+1)+'</span>'+t+'</div>';}).join('')+'</div><form id="i-plan-form">'+(w.step===0?sourceStep():w.step===1?resourceStep():landingStep())+'<div id="i-plan-error" class="field-error" role="alert"></div><div class="form-actions"><span>步骤 '+(w.step+1)+' / 3</span><button type="button" data-i-action="plan-prev"'+(w.step===0?' disabled':'')+'>上一步</button><button class="primary" type="submit" data-i-mutate>'+(w.step===2?'保存并生效（示例）':'下一步')+'</button></div></form></section>',d.views[w.kind][1]);
    if(a.locked())document.querySelectorAll('#i-plan-form input,#i-plan-form select,#i-plan-form textarea').forEach(function(el){el.disabled=true;});
  }
  function validation(){
    if(w.paymentMode==='payment'&&w.step>0){var paymentError=window.DTS_PAYMENT_FLOW.fileWizardError(w,a.params.get('editId'));if(paymentError)return paymentError;}
    if(w.fundingBatchId&&w.step>0){var fundingError=window.DTS_FUNDING_PLAN.wizardError(w);if(fundingError)return fundingError;}
    if(w.step===0){if(!w.name.trim())return '请填写任务名称。';if(w.kind!=='file'&&!w.source)return '请选择托管连接。';if(w.kind==='file'&&!w.parsed)return '请选择文件并展示解析示例。';}
    if(w.step===1){
      if(w.kind==='database'&&w.selection==='manual'&&!w.table0&&!w.table1)return '请选择需要接入的源表。';
      if(w.kind==='api'){if(Number(w.pageSize)>10000)return '每页数量不能超过10000。';return safeApiPath(w.path);}
      if(w.kind==='file'){
        if(w.append==='model'&&w.model==='archived')return '模型已归档，不能追加写入，请重新选择模型。';
        if(w.append==='model'&&!w.model)return '请选择要追加写入的模型表。';
        if(w.append!=='model'&&w.structure==='reference_existing'&&!w.reference)return '请选择结构模板表。';
        if(w.append!=='model'&&w.landing==='recreate_existing'&&!w.recreateConfirmed)return '请确认全量重建原表。';
        var names=[w.column0,w.column1];if(names.some(function(v){return !/^[A-Za-z_][A-Za-z0-9_]*$/.test(v);}))return '目标字段名只能包含字母、数字和下划线，且不能以数字开头。';if(names[0].toLowerCase()===names[1].toLowerCase())return '目标字段名不能重复。';
      }
    }
    if(w.step===2){if(w.kind!=='file'&&w.sync==='增量同步'&&!w.incrementalColumn)return '请填写增量列。';if(w.schedule==='Cron'&&!w.cron)return '请填写 Cron 表达式。';}
    return '';
  }
  a.renderers.wizard=renderWizard;
  a.renderers.detail=function(){
    var r=task(a.params.get('id'));if(!r)return a.setPage('接入任务详情','记录不存在。','<button data-i-action="plan-back">返回列表</button>',a.panel('记录不可用','<p>返回列表查看当前任务。</p>'),d.views.overview[1]);
    var deleted=r.lifecycle==='已删除',actions='<button data-i-action="plan-back" data-kind="'+r.kind+'">返回列表</button><button data-i-action="plan-edit" data-id="'+r.id+'" data-i-mutate'+(deleted?' disabled data-i-disabled="true"':'')+'>编辑计划</button><button class="primary" data-i-action="plan-execute" data-id="'+r.id+'" data-i-mutate'+(deleted||!r.revision?' disabled data-i-disabled="true" title="没有可执行的有效配置"':'')+'>立即执行</button><button data-i-action="plan-delete" data-id="'+r.id+'" data-i-mutate'+(deleted?' disabled data-i-disabled="true"':'')+'>删除计划</button><button data-i-action="refresh">刷新</button>';
    var overview=a.panel('接入配置摘要',a.kv([['任务编号',r.id],['接入方式',d.views[r.kind][0]],['同步模式',r.sync],['源数据源',r.source||'文件示例'],['目标类型','PostgreSQL（示例）'],['调度表达式',r.schedule],['创建人',r.owner],['最近修改','示例记录'],['默认策略版本','v1（示例）'],['有效配置校验','demo-config-v'+r.revision]]))+a.panel('最近运行',r.run==='尚未运行'?'<p>尚无运行记录</p>':a.kv([['状态',r.run],['执行编号','DEMO_RUN_'+r.id],['开始时间',r.last],['写入行数','未提供'],['错误行数','未提供']]))+a.panel('同步范围',a.table(['源表 / 资源','目标表'],[[r.resource,r.target]]));
    var quality=a.panel(r.kind==='file'?'文件质量检测（可选）':'异常数据与运行后检查',a.kv([['检查阶段',r.kind==='file'?'文件预检（示例）':'运行后检查（示例）'],['绑定状态','未绑定'],['质量数据集','未记录'],['最近验证','未执行'],['接入后正式验证','未执行'],['质量检测状态','尚未执行真实检测']])+'<div class="toolbar"><a class="button" href="governance-native.html?view=quality-rule-list">配置数据质量规则</a><a class="button" href="governance-native.html?view=quality-report">查看质量报告</a></div>')+a.panel('质量检测暂存区（可选）','<p class="small muted">固定异常行示例，不代表所选文件的检测结果。</p>'+a.table(['行号','business_code','amount','检查结果'],[['3','','100.00','业务编码缺失']])+'<button data-i-action="plan-staging-edit">修正暂存行（示例）</button>');
    var history=a.panel('运行历史',a.table(['执行ID','触发方式','回填窗口','状态','开始时间','结束时间','执行时长','排队等待','读取行数','写入行数','错误行数','API资源','水位推进','失败分类','错误信息','日志'],r.run==='尚未运行'?[]:[['DEMO_RUN_'+r.id,'手动（示例）','—',r.run,r.last,'未提供','未提供','未提供','未提供','未提供','未提供',r.kind==='api'?r.resource:'—','未检查','未提供','无真实运行结果','固定示例']]))+a.panel('水位状态',a.table(['源表','最新水位','最近运行ID','更新时间'],[[r.resource,'未验证','—','—']]));
    var changes=a.panel('接入变更记录',a.table(['发生时间','变更类型','摘要','风险','状态','记录人'],[['示例记录','配置示例','本地示例版本 v'+r.revision,'未评估','示例已登记','示例用户']]));
    a.setPage(r.name,'统一查看配置、运行历史、质量和变更记录。',actions,'<section class="card"><div class="i-context"><strong>'+e(r.id)+'</strong><span class="status">'+e(r.lifecycle)+'</span><span class="level">'+e(r.classification)+'</span></div><div class="tabs" role="tablist" aria-label="接入任务详情">'+[['overview','概览'],['history','运行历史'],['quality',r.kind==='file'?'文件预检':'异常数据'],['changes','变更记录']].map(function(p,i){return '<button role="tab" aria-selected="'+(i===0?'true':'false')+'" class="'+(i===0?'active':'')+'" data-tab="i-'+p[0]+'">'+p[1]+'</button>';}).join('')+'</div><div class="tab-panel" data-panel="i-overview">'+overview+(r.plan&&r.plan.fundingBatchId?window.DTS_FUNDING_PLAN.detailPanel(r,a):'')+(r.plan&&r.plan.paymentMode==='payment'?window.DTS_PAYMENT_FLOW.filePanel(r,a):'')+(r.id==='DEMO_TASK_1'&&window.DTS_PAYMENT_FLOW?window.DTS_PAYMENT_FLOW.render():'')+'</div><div class="tab-panel" data-panel="i-history" hidden>'+history+'</div><div class="tab-panel" data-panel="i-quality" hidden>'+quality+'</div><div class="tab-panel" data-panel="i-changes" hidden>'+changes+'</div></section>'+a.notice,d.views[r.kind][1]);
  };
  document.addEventListener('submit',function(event){
    if(event.target.id!=='i-plan-form')return;event.preventDefault();if(a.locked())return;collect();var error=validation();if(error){document.querySelector('#i-plan-error').textContent=error;return;}
    if(w.step<2){w.step++;renderWizard();return;}
    var old=task(a.params.get('editId')),r=Object.assign({},old||{id:'DEMO_TASK_'+(d.tasks.length+1),owner:'示例负责人',last:'—',run:'尚未运行'}, {name:w.name,kind:w.kind,description:w.description,source:w.source,resource:w.kind==='file'?w.fileName:w.kind==='api'?w.path:w.selection==='all'?(w.schema||'public')+'.*':(w.table0?'public.project_payment':'public.demo_archive'),sync:w.kind==='file'?'全量同步':w.sync,lifecycle:'活跃',health:'未评估',healthReason:'尚未实际运行',classification:w.classification||'内部',target:w.append==='model'?'public.dwd_project_payment':w.targetTable||'public.ods_project_payment',schedule:w.schedule,revision:(old?old.revision:0)+1,plan:Object.assign({},w)});
    if(w.paymentMode==='payment'){var paymentError=window.DTS_PAYMENT_FLOW.bindFileTask(r,w);if(paymentError){document.querySelector('#i-plan-error').textContent=paymentError;return;}}
    if(w.fundingBatchId){var fundingError=window.DTS_FUNDING_PLAN.recordIntake(r.id,w.fundingBatchId);if(fundingError){document.querySelector('#i-plan-error').textContent=fundingError;return;}}if(old)Object.assign(old,r);else d.tasks.push(r);w=null;a.go('detail',{id:r.id});ui.toast('仅本地示例配置已保存并生效；未启动任务或写入后台');
  });
  document.addEventListener('change',function(event){
    var input=event.target;if(!input.closest('#i-plan-form'))return;
    if(input.name==='file'){if(w.paymentMode==='payment'){w.paymentFileId='';w.readToken++;}w.fileName=input.files[0]?input.files[0].name:'';w.parsed=false;document.querySelector('#i-file-name').textContent=w.fileName||'尚未选择文件';document.querySelector('#i-file-preview').textContent='文件已改变，请重新展示解析示例。';return;}
    collect();if(input.name==='paymentMode'){w.parsed=false;w.paymentFileId='';w.readToken++;if(w.paymentMode==='payment'){w.targetTable='public.ods_project_payment';w.autoId=false;}renderWizard();return;}if(input.name==='paymentSheet'&&w.paymentMode==='payment'){for(var n=0;n<64;n++){delete w['column'+n];delete w['type'+n];}window.DTS_PAYMENT_FLOW.seedFileWizard(w);renderWizard();return;}
    if(['append','structure','landing','fileLoadMode','schedule','sync','selection'].indexOf(input.name)>=0){
      if(input.name==='structure'&&w.structure==='manual'){w.reference='';w.landing='create_new';w.recreateConfirmed=false;}
      if(input.name==='landing'){w.recreateConfirmed=false;if(w.landing==='recreate_existing'){w.targetTable=w.reference;w.fileLoadMode='replace';}else if(!w.targetTable)w.targetTable='public.ods_demo_import';}
      if(input.name==='append'){w.model='';w.recreateConfirmed=false;}
      renderWizard();
    }
    if(input.name==='reference'&&w.landing==='recreate_existing'){w.targetTable=w.reference;document.querySelector('[name=targetTable]').value=w.targetTable;}
    if(input.name==='sheet'){w.parsed=true;ui.toast('已切换固定工作表示例；未读取实际文件');}
  });
  document.addEventListener('input',function(event){
    if(!event.target.closest('#i-plan-form')||!w)return;
    if(w.kind==='api'&&w.step===1){w.apiPreview=false;document.querySelector('#i-api-preview').textContent='资源配置已改变，请重新预览示例。';}
    if(w.kind==='database'&&w.step===1&&['schema','pattern','sourceSystem'].indexOf(event.target.name)>=0){w.discovered=false;w.table0=false;w.table1=false;document.querySelector('#i-discovered').textContent='发现条件已改变，请重新发现源表示例。';}
  });
  document.addEventListener('click',function(event){
    var b=event.target.closest('[data-i-action]');if(!b||b.disabled)return;var action=b.dataset.iAction,r=task(b.dataset.id);
    if(action==='plan-back'){w=null;a.go(b.dataset.kind||kind());}
    if(action==='plan-prev'){collect();w.step=Math.max(0,w.step-1);renderWizard();}
    if(action==='plan-edit'&&!a.locked()&&r&&r.lifecycle!=='已删除'){w=null;a.go('wizard',{kind:r.kind,editId:r.id});}
    if(action==='plan-discover'&&!a.locked()){collect();w.discovered=true;document.querySelector('#i-discovered').innerHTML=discovered();}
    if(action==='plan-api-preview'&&!a.locked()){collect();var error=safeApiPath(w.path);if(error){document.querySelector('#i-plan-error').textContent=error;return;}w.apiPreview=true;document.querySelector('#i-plan-error').textContent='';document.querySelector('#i-api-preview').innerHTML='<p class="notice warn">固定小样本示例，不代表当前 API 已连接或解析成功。</p>'+a.table(['business_code','amount'],[['DEMO-001','1200.50']]);}
    if(action==='plan-file-preview'&&!a.locked()){
      collect();if(w.paymentMode==='payment'){window.DTS_PAYMENT_FLOW.readWizardFile(w,a);return;}if(!w.fileName||! /\.(csv|xls|xlsx)$/i.test(w.fileName)){document.querySelector('#i-plan-error').textContent='请选择 CSV 或 Excel 文件，其他格式请从补充评审入口查看。';return;}w.parsed=true;document.querySelector('#i-plan-error').textContent='';document.querySelector('#i-file-preview').innerHTML='<p class="notice ok">固定解析示例已展示；未读取或上传所选文件。</p>'+select('sheet','工作表',['示例 Sheet1','示例 Sheet2']);
    }
    if(action==='plan-fill-columns'&&!a.locked()){collect();w.column0='business_code';w.column1='amount';w.type0='varchar(64)';w.type1='numeric(18,2)';renderWizard();ui.toast('已按顺序填充示例目标字段，请核对映射');}
    if(action==='plan-execute'&&!a.locked()&&r&&r.lifecycle!=='已删除'&&r.revision){r.run='待执行（示例）';r.health='运行中';r.last='尚未实际执行';a.render();ui.toast('仅展示提交后的等待反馈；没有提交或执行真实任务');}
    if(action==='plan-delete'&&!a.locked()&&r&&r.lifecycle!=='已删除'){
      ui.drawer('确认删除接入计划','<p>删除“'+e(r.name)+'”？示例记录及历史仍保留，只变更本页状态。</p>','<button data-close-drawer>取消</button><button class="primary" id="i-confirm-delete-plan">删除本地示例</button>');document.querySelector('#i-confirm-delete-plan').onclick=function(){if(a.locked())return;r.lifecycle='已删除';ui.closeDrawer();a.render();};
    }
    if(action==='plan-staging-edit'&&!a.locked())ui.drawer('修正暂存行 #3','<form data-static-form="暂存行修正示例">'+a.field('business_code','business_code','','text',{required:true})+a.field('amount','amount','100.00')+'<button class="primary" type="submit">保存修正示例</button><div class="state-feedback"></div></form>'+a.notice);
  });
  a.render();
}());
