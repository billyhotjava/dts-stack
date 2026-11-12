(function(){
  'use strict';
  if(window.DTS_DEMO.page!=='modeling-native')return;
  var ui=window.DTS_UI,d=window.DTS_MODELING_DATA,p=new URLSearchParams(location.search);
  var M=window.DTS_M={data:d,e:ui.escape,view:p.get('view')||'home-workspace',page:1,size:10,query:'',filters:{},tabs:[],active:'directory',step:'design',dirty:false,pins:{},selectedMetric:null,metricTab:'definition',reverse:{step:0,file:'',checked:false,generated:false},graph:{query:'',kind:'',focus:'',direction:'ALL',selected:''}};
  M.views=window.DTS_MODELING_VIEWS;
  M.meta=function(){return M.views.find(function(v){return v.key===M.view;})||M.views.find(function(v){return v.key==='home-workspace';});};
  M.note='<p class="m-local">静态示例；通过评审服务打开可在当前浏览器会话保存修改，文件预览仅本页有效。未执行真实导入、构建、发布或计算。</p>';
  M.btn=function(label,action,id,disabled,mutate){return '<button type="button" class="text-button" data-m-action="'+action+'"'+(id?' data-id="'+M.e(id)+'"':'')+(disabled?' disabled data-m-fixed="true"':'')+(mutate?' data-m-mutate':'')+'>'+M.e(label)+'</button>';};
  M.field=function(name,label,value,type,options){
    options=options||{};type=type||'text';var e=M.e,attrs=' name="'+e(name)+'" id="m-'+e(name)+'"'+(options.required?' required':'')+(options.disabled?' disabled data-m-fixed="true"':'')+(options.mutate===false?'':' data-m-mutate');
    var input;
    if(type==='select')input='<select'+attrs+'>'+value.map(function(x){var a=Array.isArray(x)?x:[x,x];return '<option value="'+e(a[0])+'"'+(String(a[0])===String(options.value)?' selected':'')+(a[2]?' disabled':'')+'>'+e(a[1])+'</option>';}).join('')+'</select>';
    else if(type==='textarea')input='<textarea'+attrs+'>'+e(value||'')+'</textarea>';
    else if(type==='checkbox')input='<input type="checkbox"'+attrs+(value?' checked':'')+'>';
    else input='<input type="'+type+'"'+attrs+(type==='file'?' accept="'+e(options.accept||'')+'"':' value="'+e(value==null?'':value)+'"')+(type==='number'?' min="0"':'')+'>';
    return '<label class="'+(options.wide?'wide ':'')+(type==='checkbox'?'m-check':'')+'" for="m-'+e(name)+'"><span>'+e(label)+(options.required?' *':'')+'</span>'+input+(options.note?'<small class="muted">'+e(options.note)+'</small>':'')+'</label>';
  };
  M.panel=function(title,body){return '<section class="card m-panel"><h2>'+M.e(title)+'</h2>'+body+'</section>';};
  M.kv=function(pairs){return '<dl class="m-kv">'+pairs.map(function(x){return '<div><dt>'+M.e(x[0])+'</dt><dd>'+M.e(x[1])+'</dd></div>';}).join('')+'</dl>';};
  M.table=function(headers,rows){return '<div class="table-wrap"><table class="m-table"><thead><tr>'+headers.map(function(h){return '<th>'+M.e(h)+'</th>';}).join('')+'</tr></thead><tbody>'+rows.map(function(row){return '<tr>'+row.map(function(cell){return '<td>'+cell+'</td>';}).join('')+'</tr>';}).join('')+'</tbody></table>'+(rows.length?'':'<div class="m-empty">没有匹配记录，请调整筛选。</div>')+'</div>';};
  M.pages=function(rows){var max=Math.max(1,Math.ceil(rows.length/M.size));M.page=Math.min(M.page,max);return rows.slice((M.page-1)*M.size,M.page*M.size);};
  M.pager=function(count){return '<div class="m-pager"><span>共 '+count+' 条</span>'+M.btn('上一页','previous','',M.page===1)+'<span>'+M.page+' / '+Math.max(1,Math.ceil(count/M.size))+'</span>'+M.btn('下一页','next','',M.page*M.size>=count)+'<select id="m-size" data-page-size aria-label="每页条数">'+[10,20,50].map(function(n){return '<option'+(n===M.size?' selected':'')+'>'+n+'</option>';}).join('')+'</select></div>';};
  M.filtered=function(rows){return rows.filter(function(r){return (!M.query||[r.code,r.name,r.definition,r.owner].join(' ').toLowerCase().indexOf(M.query.toLowerCase())>=0)&&Object.keys(M.filters).every(function(k){return !M.filters[k]||r[k]===M.filters[k];});});};
  M.search=function(placeholder,filters){return '<form id="m-search" class="m-toolbar"><input data-search name="keyword" aria-label="'+M.e(placeholder)+'" placeholder="'+M.e(placeholder)+'" value="'+M.e(M.query)+'"><button type="submit">查询</button>'+(filters||[]).map(function(f){return '<select data-filter data-m-filter="'+f[0]+'" aria-label="'+M.e(f[1])+'"><option value="">全部'+M.e(f[1])+'</option>'+f[2].map(function(v){return '<option'+(M.filters[f[0]]===v?' selected':'')+'>'+M.e(v)+'</option>';}).join('')+'</select>';}).join('')+M.btn('重置','reset')+'</form>';};
  M.setPage=function(title,actions,body){
    var meta=M.meta();document.querySelector('.page-head h1').textContent=title;document.querySelector('.page-head p').textContent='沿用现有页面结构，在对应位置补齐本轮需要评审的内容。';document.querySelector('.head-actions').innerHTML=actions||'';
    var business=document.querySelector('.business-view');business.innerHTML=body;business.classList.add('m-view');business.dataset.modelingView=M.view;document.title=title+' · DTS界面评审';
    document.querySelector('.breadcrumbs').textContent=meta.menu_path.join(' / ');
    document.querySelectorAll('.sidebar a').forEach(function(a){a.classList.toggle('active',a.dataset.hostRoute===meta.route);if(a.classList.contains('active'))a.closest('details').open=true;});
    var metadata=window.DTS_DEMO.pages['modeling-native'];metadata.route=meta.route;metadata.title=title;metadata.source=meta.component;
    M.lock();
  };
  M.lock=function(){
    document.querySelectorAll('[data-m-mutate]').forEach(function(el){el.disabled=ui.isLocked()||el.dataset.mFixed==='true';el.setAttribute('aria-disabled',String(el.disabled));if(ui.isLocked())el.title='当前示例角色只可查看';});
    document.querySelectorAll('[data-m-fixed]').forEach(function(el){el.disabled=true;});
    var business=document.querySelector('.business-view');business.dataset.readonly=String(ui.isLocked());
    document.querySelectorAll('.m-embedded').forEach(function(frame){var id=frame.dataset.modelFrame;var send=function(){if(!frame.isConnected||!frame.contentWindow)return;frame.contentWindow.postMessage({type:'s109-review-state',locked:ui.isLocked()||Boolean(M.model&&(M.model.state==='已归档'||M.historical)),modelId:id,operatorState:id&&M.operatorStates&&M.operatorStates[id]},'*');};send();frame.onload=send;});if(M.model)document.querySelectorAll('[data-m-model-form] input:not([data-m-column]),[data-m-model-form] select,[data-m-model-form] textarea').forEach(function(el){if(M.model.state==='已归档'||M.historical)el.disabled=true;});
    document.querySelectorAll('[data-m-column]').forEach(function(el){el.disabled=el.dataset.mColumn==='name';el.setAttribute('aria-disabled',String(el.disabled));if(!el.disabled)el.removeAttribute('title');});
    if(M.selectedMetric&&M.selectedMetric.state==='已发布')document.querySelectorAll('[data-m-metric-form] input,[data-m-metric-form] select,[data-m-metric-form] textarea').forEach(function(el){el.disabled=true;});
  };
  M.confirmLeave=function(){if(!M.dirty)return true;return window.confirm('当前内容尚未保存，是否放弃修改？');};
  M.go=function(view){if(!M.confirmLeave())return;ui.closeDrawer();M.modelDrafts={};M.tabs=[];M.metricDirty=false;M.view=view;M.page=1;M.query='';M.filters={};M.dirty=false;M.model=null;M.selectedMetric=null;history.replaceState(null,'',location.pathname+'?view='+encodeURIComponent(view));renderModelingReview();};
  M.formValues=function(form){var out=Object.fromEntries(new FormData(form).entries());form.querySelectorAll('input[type=checkbox]').forEach(function(el){out[el.name]=el.checked;});return out;};
  M.error=function(text){var el=document.querySelector('#m-error');if(el)el.textContent=text;else ui.toast(text,true);};
  M.dialog=function(title,content,save){ui.drawer(title,'<form id="m-dialog-form" class="m-view"><div class="m-form">'+content+'</div><p class="m-error" id="m-error" role="alert"></p></form>','<button data-close-drawer>取消</button>'+(save?'<button type="submit" class="primary" form="m-dialog-form" data-m-mutate>保存示例</button>':''),true);M.saveDialog=save;M.lock();};
  M.embed=function(file,title){return '<iframe class="m-embedded"'+(file.indexOf('model-editor.html')===0&&M.model?' data-model-frame="'+M.e(M.model.id)+'"':'')+' src="'+file+(file.indexOf('?')>=0?'&':'?')+'embedded=1" title="'+M.e(title)+'" loading="lazy"></iframe>';};
  M.home=function(){
    M.setPage('建模概览',M.btn('查看全景关系','goto','graphs-models'),'<div class="m-stats">'+[['业务分类',1],['数据模型',d.models.length],['数据标准',d.standards.fields.length+d.standards.codes.length],['指标定义',Object.keys(d.metrics).reduce(function(n,k){return n+d.metrics[k].length;},0)]].map(function(x){return '<div class="m-stat">'+x[0]+'<strong>'+x[1]+'</strong><small>本地示例对象数</small></div>';}).join('')+'</div><div class="m-grid">'+M.panel('最近模型',M.table(['名称','模型类型','状态','操作'],d.models.slice(0,3).map(function(r){return [M.e(r.name),M.e(r.type),M.e(r.state),M.btn('打开模型','home-model',r.id)];})))+M.panel('交付状态',M.kv([['草稿',d.models.filter(function(r){return r.state==='草稿';}).length],['待构建','示例待办，不表示真实环境'],['已发布','仅固定样例状态'],['运行结果','未提供真实证据']]))+M.panel('待处理',d.models.filter(function(r){return r.state==='草稿';}).map(function(r){return '<p>'+M.btn('完善 '+r.name,'home-model',r.id)+'</p>';}).join(''))+M.panel('快速入口',['dimensions-workbench','dimensions-reverse','standards-fields','metrics-atomic','graphs-models','tools-toolbox'].map(function(key){var v=M.views.find(function(v){return v.key===key;});return '<p>'+M.btn(v.title,'goto',key)+'</p>';}).join(''))+'</div>'+M.note);
  };
  document.addEventListener('submit',function(event){
    if(event.target.id==='m-search'){event.preventDefault();M.query=new FormData(event.target).get('keyword').trim();M.page=1;renderModelingReview();}
    if(event.target.id==='m-dialog-form'){event.preventDefault();if(ui.isLocked()||!event.target.reportValidity())return;M.saveDialog(M.formValues(event.target));}
    if(event.target.id==='m-model-form'||event.target.id==='m-metric-form')event.preventDefault();
  });
  document.addEventListener('change',function(event){
    var el=event.target;
    if(el.id==='review-state'){M.lock();return;}
    if(el.id==='m-size'){M.size=Number(el.value);M.page=1;renderModelingReview();}
    if(el.hasAttribute('data-m-filter')){M.filters[el.dataset.mFilter]=el.value;M.page=1;renderModelingReview();}
  });
  document.addEventListener('click',function(event){
    var el=event.target.closest('[data-m-action]');if(!el||el.disabled)return;var action=el.dataset.mAction,id=el.dataset.id;
    if(ui.isLocked()&&el.hasAttribute('data-m-mutate'))return;
    if(action==='goto')return M.go(id);
    if(action==='home-model'){M.go('dimensions-workbench');M.openModel(id);return;}
    if(action==='previous'){M.page--;return renderModelingReview();}if(action==='next'){M.page++;return renderModelingReview();}
    if(action==='reset'){M.query='';M.filters={};M.page=1;return renderModelingReview();}
    if(action==='refresh')return ui.toast('已刷新本地示例；未查询后台');
    if(M.actions[action])M.actions[action](id,el);
  });
  window.addEventListener('beforeunload',function(event){if(M.dirty){event.preventDefault();event.returnValue='';}});
  M.operatorStates={};
  window.addEventListener('message',function(event){
    if(!event.data||event.data.type!=='s109-operator-state')return;
    var frame=Array.from(document.querySelectorAll('iframe[data-model-frame]')).find(function(x){return x.contentWindow===event.source;});
    if(!frame)return;var id=frame.dataset.modelFrame;M.operatorStates[id]=event.data.state;
    if(event.data.dirty&&M.modelDrafts[id]&&!ui.isLocked()){M.modelDrafts[id].dirty=true;M.syncDirty();}
  });
  M.actions={};
  function renderModelingReview(){
    if(M.view.indexOf('standards-')===0)M.standards();
    else if(M.view==='dimensions-workbench')M.workbench();
    else if(M.view==='dimensions-reverse')M.reversePage();
    else if(M.view.indexOf('metrics-')===0)M.metrics();
    else if(M.view.indexOf('graphs-')===0)M.graphPage();
    else if(M.view.indexOf('tools-')===0)M.tools();
    else M.home();
  }
  M.render=renderModelingReview;
}());
