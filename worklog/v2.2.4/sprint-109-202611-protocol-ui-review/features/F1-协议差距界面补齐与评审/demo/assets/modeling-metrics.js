(function(){
  'use strict';var M=window.DTS_M;if(!M)return;var d=M.data,ui=window.DTS_UI,e=M.e;
  M.metricKind=function(){return M.view.slice(8);};
  M.metricLimited=function(){return ['modifiers','periods'].indexOf(M.metricKind())>=0;};
  M.metricRows=function(){return M.filtered(d.metrics[M.metricKind()]);};
  M.metrics=function(){
    var kind=M.metricKind(),rows=M.metricRows(),selected=M.selectedMetric,title=M.meta().title;
    var directory='<aside class="m-directory" aria-label="指标对象目录"><h3>'+e(title)+'</h3><input data-search id="m-metric-directory-query" aria-label="搜索指标目录" placeholder="搜索指标" value="'+e(M.query)+'">'+rows.map(function(r){return '<button data-m-action="metric-open" data-id="'+r.id+'" class="'+(selected&&r.id===selected.id?'active':'')+'">'+e(r.name)+'<br><small>'+e(r.code)+' · v'+r.version+'</small></button>';}).join('')+'</aside>';
    var body;
    if(!selected){
      body=M.panel(title+'列表',M.search('搜索指标编码、名称、业务口径或负责人',[['category','业务分类',['示例业务分类']],['domain','数据域',['示例数据域']]])+M.table(['选择','编码','名称','业务口径','业务分类','数据域','数仓分层','版本','状态','负责人','操作'],M.pages(rows).map(function(r){return ['<input type="checkbox" data-m-metric-select="'+r.id+'" aria-label="选择'+e(r.name)+'"'+((M.metricSelection||[]).indexOf(r.id)>=0?' checked':'')+'>',e(r.code),M.btn(r.name,'metric-open',r.id),'<span class="m-long">'+e(r.definition)+'</span>',e(r.category),e(r.domain||'跨域'),'DWS','v'+r.version,e(r.state),e(r.owner),M.btn('编辑','metric-open',r.id)];}))+M.pager(rows.length)+(!M.metricLimited()?M.btn('批量计算','metric-batch-calculate','',!(M.metricSelection||[]).length,true):''));
    }else body=M.metricEditor();
    M.setPage(title,selected?'':M.btn('刷新','refresh')+M.btn('新建'+title,'metric-create','',false,true),'<div class="m-columns">'+directory+'<div>'+body+'</div></div>'+M.note);
    M.lock();
  };
  M.metricEditor=function(){
    var r=M.selectedMetric,f=M.field,limited=M.metricLimited(),published=r.state==='已发布',tabs=limited?[['definition','限定规则']]:[['definition','指标定义'],['analysis','指标分析'],['implementation','计算实现']];
    var toolbar='<div class="m-toolbar">'+M.btn('返回指标列表','metric-back')+M.btn('保存','metric-save','',published,true)+(limited?M.btn(published?'发布新版本':'发布限定规则','metric-publish','',!r.saved,true):M.btn('校验','metric-validate','',!r.saved,true)+M.btn(published?'发布新版本':'发布','metric-publish','',!r.saved,true)+M.btn('提交计算','metric-calculate','',!published||!r.saved,true))+M.btn('归档','metric-archive','',!r.saved,true)+'</div>';
    var content='';
    if(M.metricTab==='definition'){
      content='<form id="m-metric-form" data-m-metric-form><fieldset'+(published?' disabled':'')+'><h3>'+(limited?'限定规则基本信息':'指标基本信息')+'</h3><div class="m-form">'+f('code','英文缩写',r.code,'text',{required:true,disabled:r.saved})+f('name','中文名称',r.name,'text',{required:true})+f('kind','对象类型',[M.meta().title],'select',{disabled:true})+f('category','业务分类',['','示例业务分类'],'select',{required:!limited,value:r.category})+f('domain','数据域',['', '示例数据域'],'select',{required:!limited&&M.metricKind()!=='composite',value:r.domain})+(!limited&&M.metricKind()==='atomic'?f('process','业务过程',['','示例业务过程'],'select',{required:true,value:r.process}):'')+(!limited?f('group','指标分组编码',r.group):'')+f('owner','负责人',['','示例负责人'],'select',{value:r.owner})+f('department','责任部门',['','示例部门'],'select',{value:r.department})+f('definition',limited?'业务含义与限定范围':'业务口径',r.definition,'textarea',{required:true,wide:true})+'</div>';
      if(!limited){
        content+='<h3>计算口径</h3><p>公式计算固定引用上游指标版本；预计算读取已经加工的结果字段。</p><div class="m-form">';
        if(M.metricKind()==='atomic')content+=f('source','来源模型',[['','请选择模型']].concat(d.models.filter(function(x){return x.type!=='维度';}).map(function(x){return [x.id,x.name+' · r'+x.revision];})),'select',{required:true,value:r.source})+f('field','度量字段',[[r.field||'amount',r.field||'amount'],['record_id','record_id']],'select',{required:true,value:r.field})+f('aggregation','聚合方式',['SUM','COUNT','AVG','MIN','MAX','COUNT_DISTINCT'],'select',{required:true,value:r.aggregation});
        else content+=f('mode','执行方式',['公式计算','预计算'],'select',{value:r.mode,required:true})+f('upstream','上游指标版本',['demo_atomic@1','demo_atomic@2'],'select',{required:true,value:r.upstream})+f('formula','受控计算公式',r.formula,'textarea',{required:r.mode!=='预计算',wide:true})+(r.mode==='预计算'?f('source','加工模型',d.models.map(function(x){return [x.id,x.name];}),'select',{value:r.source,required:true})+f('field','结果字段',r.field,'text',{required:true}):'');
        content+=f('unit','数据单位',r.unit)+f('scale','小数位数',r.scale,'number')+'</div><h3>分析设置</h3><div class="m-form">'+f('analysis','分析方式',['时间趋势','维度对比','指标对比'],'select',{value:r.analysis})+f('timeField','时间字段',r.timeField||'')+f('dimensions','分析维度',r.dimensions||'')+f('filters','筛选条件',r.filters||'','textarea',{wide:true})+f('threshold','预警阈值',r.threshold||'')+'</div>';
      }
      content+='</fieldset></form>';
    }else if(M.metricTab==='analysis'){
      content='<h3>指标分析</h3><div class="m-toolbar"><label>时间范围 <input type="date" value="2026-11-01"></label><label>至 <input type="date" value="2026-11-07"></label>'+M.btn('查看固定图表示例','metric-analysis')+'</div><div id="m-analysis-result"><p>尚未查询真实数据。可查看固定图表示例以评审趋势和明细呈现。</p></div>';
    }else content='<h3>计算实现</h3>'+M.kv([['执行方式',r.mode||'模型聚合'],['来源模型',r.source],['度量 / 结果字段',r.field||'—'],['上游固定版本',r.upstream||'不适用'],['当前定义版本','v'+r.version],['真实校验与计算','未执行']])+(!M.metricLimited()?'<h3>计算历史</h3>'+M.table(['时间','指标版本','状态','结果'],d.metricHistory.filter(function(x){return x.id===r.id;}).map(function(x){return ['本次本地会话','v'+x.version,e(x.state),'未提供真实结果'];})): '');
    return '<section class="m-stage"><h2>'+e(r.name)+' <span class="m-pill">'+e(r.state)+' · v'+r.version+'</span>'+(M.metricDirty?' *':'')+'</h2>'+toolbar+'<div class="m-tabs">'+tabs.map(function(x){return M.btn(x[1],'metric-editor-tab',x[0]);}).join('')+'</div>'+content+'<p id="m-error" role="alert" class="m-error"></p></section>';
  };
  M.openMetric=function(id){if(M.metricDirty&&!M.confirmLeave())return;M.selectedMetric=JSON.parse(JSON.stringify(d.metrics[M.metricKind()].find(function(x){return x.id===id;})));M.metricDirty=false;M.syncDirty();M.metricTab='definition';M.metrics();};
  M.saveMetric=function(){
    var r=M.selectedMetric;if(!r||r.state==='已发布')return false;
    if(!r.code.trim()||!r.name.trim()||!r.definition.trim())return M.error('请填写英文缩写、中文名称和业务口径或限定范围'),false;
    if(!/^[A-Za-z_][A-Za-z0-9_]*$/.test(r.code))return M.error('英文缩写请使用字母、数字和下划线'),false;
    if(!M.metricLimited()&&(!r.category||(M.metricKind()!=='composite'&&!r.domain)))return M.error('请填写业务分类和数据域'),false;
    if(!M.metricLimited()&&M.metricKind()==='atomic'&&(!r.process||!r.source||!r.field))return M.error('原子指标需要业务过程、来源模型和度量字段'),false;
    if(!M.metricLimited()&&M.metricKind()!=='atomic'&&r.mode==='公式计算'&&!r.formula.trim())return M.error('公式计算需要受控计算公式'),false;
    var catalog=d.metrics[M.metricKind()];if(catalog.some(function(x){return x.id!==r.id&&x.code===r.code;}))return M.error('指标英文缩写已经存在'),false;
    r.saved=true;var index=catalog.findIndex(function(x){return x.id===r.id;});if(index<0)catalog.unshift(JSON.parse(JSON.stringify(r)));else catalog[index]=JSON.parse(JSON.stringify(r));M.metricDirty=false;M.syncDirty();M.metrics();ui.toast('指标定义已保存（本地示例）');return true;
  };
  M.actions['metric-open']=M.openMetric;
  M.actions['metric-create']=function(){if(M.metricDirty&&!M.confirmLeave())return;M.selectedMetric={id:'metric-'+Date.now(),code:'',name:'',definition:'',category:'',domain:'',process:'',owner:'',department:'',state:'草稿',version:1,source:'',field:'',mode:M.metricKind()==='atomic'?'模型聚合':'公式计算',aggregation:'SUM',formula:'',upstream:'demo_atomic@1',unit:'',scale:2,analysis:'时间趋势',saved:false};M.metricDirty=true;M.syncDirty();M.metricTab='definition';M.metrics();};
  M.actions['metric-back']=function(){if(M.metricDirty&&!M.confirmLeave())return;M.selectedMetric=null;M.metricDirty=false;M.syncDirty();M.metrics();};
  M.actions['metric-save']=M.saveMetric;
  M.actions['metric-editor-tab']=function(tab){M.metricTab=tab;M.metrics();};
  M.actions['metric-validate']=function(){var r=M.selectedMetric;ui.drawer('指标校验 · 固定示例',M.table(['检查项','状态'],[['定义保存',M.metricDirty?'尚有未保存内容':'已保存在本地'],['业务口径','待业务确认'],['引用版本与权限','待后台校验'],['表达式执行','未执行']])+M.note);};
  M.actions['metric-publish']=function(){if(M.metricDirty)return M.error('请先保存当前修改，再评审发布操作');var r=M.selectedMetric;ui.drawer('指标发布 · 确认示例',M.kv([['名称',r.name],['当前版本','v'+r.version],['发布动作',r.state==='已发布'?'发布新版本':'发布当前定义'],['真实发布','未执行']])+'<p>发布后版本固定，已发布定义不可直接编辑。此稿只改变示例状态。</p>'+M.note,'<button data-close-drawer>取消</button>'+M.btn('确认示例发布','metric-publish-confirm','',false,true),true);M.lock();};
  M.actions['metric-publish-confirm']=function(){var r=M.selectedMetric;if(r.state==='已发布')r.version++;r.state='已发布';var index=d.metrics[M.metricKind()].findIndex(function(x){return x.id===r.id;});d.metrics[M.metricKind()][index]=JSON.parse(JSON.stringify(r));ui.closeDrawer();M.metrics();ui.toast('已切换为已发布示例；未发布真实指标');};
  M.actions['metric-calculate']=function(){var r=M.selectedMetric;if(r.state!=='已发布')return;d.metricHistory.unshift({id:r.id,version:r.version,state:'等待（示例，未提交）'});ui.drawer('指标计算 · 等待示例','<p role="status">固定版本 v'+r.version+' 的计算请求处于等待示例状态，未向后台提交，结果值暂不展示。</p>'+M.note,'<button data-close-drawer>关闭</button>'+M.btn('查看失败示例','metric-calculate-fail'),true);};
  M.actions['metric-calculate-fail']=function(){d.metricHistory[0].state='失败（示例）';ui.drawer('计算失败 · 示例','<p role="alert">示例原因：上游结果尚未就绪。指标定义和已发布版本保持不变，当前没有计算结果。</p>'+M.note);};
  M.actions['metric-batch-calculate']=function(){var selection=M.metricSelection||[],rows=d.metrics[M.metricKind()].filter(function(x){return selection.indexOf(x.id)>=0;});ui.drawer('批量计算 · 资格检查',M.table(['指标','状态','结果'],rows.map(function(r){return [e(r.name),e(r.state),r.state==='已发布'?'可提交计算（本稿未提交）':'草稿不可计算'];}))+M.note);};
  M.actions['metric-archive']=function(){var r=M.selectedMetric;if(!window.confirm('确认归档此本地指标示例？'))return;r.state='已归档';var index=d.metrics[M.metricKind()].findIndex(function(x){return x.id===r.id;});d.metrics[M.metricKind()][index]=JSON.parse(JSON.stringify(r));M.selectedMetric=null;M.metricDirty=false;M.syncDirty();M.metrics();};
  M.actions['metric-analysis']=function(){document.querySelector('#m-analysis-result').innerHTML='<p>固定示例趋势，未读取指标数据。</p><svg viewBox="0 0 700 230" role="img" aria-label="固定示例指标趋势"><path d="M50 20V190H680" fill="none" stroke="#a2b4cd"/><polyline points="50,160 150,130 250,140 350,80 450,110 550,50 650,65" fill="none" stroke="#438beb" stroke-width="3"/><text x="52" y="220" fill="#657990">11-01</text><text x="610" y="220" fill="#657990">11-07</text></svg>'+M.table(['日期','示例值','说明'],[['2026-11-01','12','固定展示值'],['2026-11-07','25','固定展示值']]);};
  document.addEventListener('input',function(event){var el=event.target;if(el.closest('[data-m-metric-form]')&&M.selectedMetric&&M.selectedMetric.state!=='已发布'&&!ui.isLocked()){M.selectedMetric[el.name]=el.type==='number'?Number(el.value):el.value;M.metricDirty=true;M.syncDirty();}
  });
  document.addEventListener('change',function(event){var el=event.target;if(el.hasAttribute('data-m-metric-select')){M.metricSelection=M.metricSelection||[];if(el.checked)M.metricSelection.push(el.dataset.mMetricSelect);else M.metricSelection=M.metricSelection.filter(function(x){return x!==el.dataset.mMetricSelect;});var batch=document.querySelector('[data-m-action="metric-batch-calculate"]');if(batch){batch.disabled=ui.isLocked()||!M.metricSelection.length;if(M.metricSelection.length)delete batch.dataset.mFixed;else batch.dataset.mFixed='true';M.lock();}}
    if(el.closest('[data-m-metric-form]')){
      if(el.name==='category'){M.selectedMetric.domain='';M.selectedMetric.process='';M.metrics();}
      if(el.name==='domain'){M.selectedMetric.process='';M.metrics();}
      if(el.name==='mode')M.metrics();
      if(el.name==='source'){var model=d.models.find(function(x){return x.id===el.value;});M.selectedMetric.field='';var field=document.querySelector('#m-field');if(field)field.innerHTML='<option value="">请选择字段</option>'+((model&&model.fields)||[]).map(function(x){return '<option>'+e(x.name)+'</option>';}).join('');}
    }
  });
}());
