(function(){
  'use strict';
  if(['sources','connections'].indexOf(window.DTS_DEMO.page)<0)return;
  var d=window.DTS_INTEGRATION_DATA, ui=window.DTS_UI, params=new URLSearchParams(location.search);
  var home=window.DTS_DEMO.page==='connections'?'connections':'overview';
  var app={data:d,view:params.get('view')||home,params:params,page:1,size:10,query:params.get('keyword')||'',filter:'',health:'',sort:'last',ascending:false,renderers:{}};
  app.e=ui.escape;
  app.locked=function(){return ui.isLocked();};
  app.field=function(name,label,value,type,options){
    options=options||{};type=type||'text';var e=app.e,id='i-field-'+name,attrs=' id="'+id+'" name="'+e(name)+'"'+(options.required?' required':'')+(options.disabled?' disabled data-i-fixed="true"':'');
    var control;
    if(type==='select')control='<select'+attrs+'>'+value.map(function(option){var v=Array.isArray(option)?option[0]:option,t=Array.isArray(option)?option[1]:option;return '<option value="'+e(v)+'"'+(String(v)===String(options.value)?' selected':'')+(Array.isArray(option)&&option[2]?' disabled':'')+'>'+e(t)+'</option>';}).join('')+'</select>';
    else if(type==='textarea')control='<textarea'+attrs+'>'+e(value||'')+'</textarea>';
    else if(type==='checkbox')control='<input type="checkbox"'+attrs+(value?' checked':'')+'>';
    else control='<input type="'+type+'"'+attrs+' value="'+(type==='file'?'':e(value||''))+'"'+(options.accept?' accept="'+e(options.accept)+'"':'')+(type==='number'?' min="1"':'')+'>';
    return '<div class="field'+(type==='textarea'?' wide':'')+'"><label for="'+id+'"'+(options.required?' class="required"':'')+'>'+e(label)+'</label>'+control+(options.note?'<p class="small muted">'+e(options.note)+'</p>':'')+'</div>';
  };
  app.button=function(text,action,id,disabled){return '<button type="button" class="text-button" data-i-action="'+action+'"'+(id?' data-id="'+app.e(id)+'"':'')+(disabled?' disabled data-i-disabled="true"':'')+'>'+app.e(text)+'</button>';};
  app.panel=function(title,body){return '<section class="card i-panel"><h2>'+app.e(title)+'</h2>'+body+'</section>';};
  app.kv=function(pairs){return '<dl class="i-descriptions">'+pairs.map(function(p){return '<div><dt>'+app.e(p[0])+'</dt><dd>'+app.e(p[1])+'</dd></div>';}).join('')+'</dl>';};
  app.table=function(columns,rows){return '<div class="table-wrap"><table class="i-table"><thead><tr>'+columns.map(function(c){return '<th>'+app.e(c)+'</th>';}).join('')+'</tr></thead><tbody>'+rows.map(function(row){return '<tr>'+row.map(function(cell){return '<td>'+app.e(cell)+'</td>';}).join('')+'</tr>';}).join('')+'</tbody></table></div>';};
  app.notice='<p class="small muted i-local-note">本地固定示例；不连接后台，不验证真实连接或执行任务，刷新后恢复。</p>';
  app.setPage=function(title,description,actions,body,host){
    document.querySelector('.page-head h1').textContent=title;document.querySelector('.page-head p').textContent=description;
    document.querySelector('.head-actions').innerHTML=actions||'';document.querySelector('.business-view').innerHTML=body;
    document.querySelector('.business-view').classList.add('i-view');document.querySelector('.business-view').dataset.iView=app.view;document.title=title+' · DTS界面评审';
    var active;
    document.querySelectorAll('.sidebar a').forEach(function(a){a.classList.remove('active');if(a.dataset.hostRoute===host){a.classList.add('active');active=a;var parent=a.parentElement;while(parent){if(parent.tagName==='DETAILS')parent.open=true;parent=parent.parentElement;}}});
    document.querySelector('.breadcrumbs').textContent=active?active.dataset.menuTrail.replace(/ → /g,' / '):title;
    var metadata=window.DTS_DEMO.pages[window.DTS_DEMO.page];metadata.route=host;metadata.title=title;
    var sourceView=Object.keys(d.views).find(function(key){return d.views[key][1]===host;}),file=d.views[sourceView][2];
    if(app.view==='wizard')file='AccessPlanWizardPage.tsx';if(app.view==='detail')file='AccessPlanDetailPage.tsx';if(app.view==='connection')file='ConnectionProfileDetailPage.tsx';
    metadata.source='source/dts-platform-webapp/src/pages/foundation/'+(file.indexOf('../')===0?file.slice(3):'access/'+file);
    app.syncLock();
  };
  app.syncLock=function(){
    document.querySelectorAll('[data-i-fixed]').forEach(function(el){el.disabled=true;});
    document.querySelectorAll('[data-i-mutate]').forEach(function(el){el.disabled=app.locked()||el.dataset.iDisabled==='true';el.setAttribute('aria-disabled',el.disabled?'true':'false');if(app.locked())el.title='当前示例角色不能维护；查看仍可用';else if(el.dataset.iDisabled!=='true')el.removeAttribute('title');});
  };
  app.go=function(view,extra){
    app.params=new URLSearchParams();app.params.set('view',view);Object.keys(extra||{}).forEach(function(k){app.params.set(k,extra[k]);});
    history.replaceState(null,'',location.pathname+'?'+app.params.toString());app.view=view;app.page=1;app.query='';app.filter='';app.health='';app.render();
  };
  app.render=function(){if(app.renderers[app.view])app.renderers[app.view]();else app.workspace();app.syncLock();};
  app.pager=function(total){
    var pages=Math.max(1,Math.ceil(total/app.size));app.page=Math.min(app.page,pages);
    return '<div class="pager"><span>共 '+total+' 条</span><button data-i-page="-1"'+(app.page===1?' disabled':'')+' aria-label="上一页">‹</button><span class="page-current">'+app.page+'</span><button data-i-page="1"'+(app.page===pages?' disabled':'')+' aria-label="下一页">›</button><select data-page-size id="i-page-size" aria-label="每页条数">'+[10,20,50].map(function(n){return '<option'+(n===app.size?' selected':'')+'>'+n+'</option>';}).join('')+'</select></div>';
  };
  app.list=function(columns,rows){
    var total=rows.length, pages=Math.max(1,Math.ceil(total/app.size));app.page=Math.min(app.page,pages);
    document.querySelector('#i-list').innerHTML='<div class="table-wrap"><table class="i-table" id="integration-table"><thead><tr>'+columns.map(function(c){return '<th'+(c.responsive?' class="i-owner"':'')+'>'+(c.sort?'<button class="text-button" data-i-sort="'+c.sort+'">'+app.e(c.title)+(app.sort===c.sort?(app.ascending?' ↑':' ↓'):'')+'</button>':app.e(c.title))+'</th>';}).join('')+'</tr></thead><tbody>'+rows.slice((app.page-1)*app.size,app.page*app.size).map(function(r){return '<tr data-i-row="'+app.e(r.id)+'">'+r.cells.map(function(c,i){return '<td'+(columns[i].responsive?' class="i-owner"':'')+'>'+c+'</td>';}).join('')+'</tr>';}).join('')+'</tbody></table>'+(total?'':'<p class="review-empty">没有匹配的示例记录，请调整筛选。</p>')+'</div>'+app.pager(total);app.syncLock();
  };
  app.workspace=function(){
    var view=['database','api','file'].indexOf(app.view)>=0?app.view:'overview', meta=d.views[view];app.view=view;
    var create=view==='overview'?'<details class="i-create-menu"><summary class="button primary" role="button" data-i-action="toggle-create" data-i-mutate>新建接入 ▾</summary><div>'+['database','api','file'].map(function(kind){return '<button data-i-action="create-plan" data-kind="'+kind+'" data-i-mutate>'+app.e(d.views[kind][0])+'</button>';}).join('')+'</div></details>':'<button class="primary" data-i-action="create-plan" data-kind="'+view+'" data-i-mutate>新建'+app.e(meta[0])+'</button>';
    var supplements=view==='overview'?app.panel('本轮补充内容（提案）','<div class="toolbar"><a class="button" href="queue-source.html">消息队列接入</a><a class="button" href="sync-plan.html">采集与同步策略</a><a class="button" href="fill-forms.html">填报表单</a><a class="button" href="fill-tasks.html">填报任务</a><a class="button" href="fill-entry.html">数据填报</a><a class="button" href="fill-summary.html">填报汇总</a></div><p class="small muted">提案放在现有接入概览内，具体角色、入口和业务规则待共同评审。</p>'):view==='file'?app.panel('文件格式与字段映射补充','<a class="button" href="file-import.html">JSON、日志与字段映射评审</a>'):'';
    app.setPage(meta[0],({overview:'统一查看数据库、API 与离线文件接入任务。',database:'管理数据库表抽取、增量策略与入湖运行。',api:'管理 HTTP 资源、鉴权引用、分页游标与运行状态。',file:'管理文件批次、解析结果与发布前检查。'})[view],'<a class="button" href="connections.html">连接管理</a>'+create,app.panel('接入任务','<form id="i-search-form" class="toolbar"><input data-search id="i-search" aria-label="搜索接入任务" placeholder="搜索任务名称、描述、接入类型或负责人" value="'+app.e(app.query)+'"><button type="submit">搜索</button><select data-filter id="i-lifecycle" aria-label="生命周期">'+['全部生命周期','活跃','草稿','暂停','已删除','状态未识别'].map(function(t,i){return '<option value="'+(i?t:'')+'">'+t+'</option>';}).join('')+'</select><select data-filter id="i-health" aria-label="健康状态">'+['全部健康状态','健康','运行中','需关注','未评估'].map(function(t,i){return '<option value="'+(i?t:'')+'">'+t+'</option>';}).join('')+'</select><span class="grow"></span><button type="button" data-i-action="refresh">刷新</button></form><div id="i-list"></div>'+app.notice)+supplements,meta[1]);
    app.update=app.workspaceRows;app.update();
  };
  app.workspaceRows=function(){
    var e=app.e, rows=d.tasks.filter(function(r){return (app.view==='overview'||r.kind===app.view)&&(!app.filter||r.lifecycle===app.filter)&&(!app.health||r.health===app.health)&&(!app.query||[r.name,r.description,r.owner,d.views[r.kind][0]].join(' ').toLowerCase().indexOf(app.query.toLowerCase())>=0);});
    rows.sort(function(a,b){return String(a[app.sort]||'').localeCompare(String(b[app.sort]||''),'zh-CN')*(app.ascending?1:-1);});
    app.list([{title:'接入名称',sort:'name'},{title:'接入方式'},{title:'来源 / 资源'},{title:'同步模式',sort:'sync'},{title:'生命周期',sort:'lifecycle'},{title:'健康状态'},{title:'最近运行',sort:'last'},{title:'负责人 / 密级',responsive:true},{title:'操作'}],rows.map(function(r){var source=d.connections.find(function(c){return c.id===r.source;});return {id:r.id,cells:[app.button(r.name,'task-detail',r.id),e(d.views[r.kind][0].replace('接入','')),e(source?source.name:'未关联')+'<br><span class="small muted">'+e(r.resource)+'</span>',e(r.sync),'<span class="status">'+e(r.lifecycle)+'</span>','<span class="status" title="'+e(r.healthReason)+'">'+e(r.health)+'</span>',e(r.run)+'<br><span class="small muted">'+e(r.last)+'</span>',e(r.owner)+' <span class="level">'+e(r.classification)+'</span>',app.button('详情','task-detail',r.id)]};}));
  };
  app.renderers.defaults=function(){
    app.setPage('默认配置','统一查看已发布的默认策略、目标和连接器能力；此页不维护配置。','<button data-i-action="refresh">刷新</button>',
      app.panel('当前默认策略','<p>统一默认值按版本发布；任务运行不会动态漂移到新版本。</p>'+app.kv([['策略标识','DEMO_ACCESS_POLICY'],['版本','v1（示例）'],['激活时间','2026-11-11 09:00（示例）'],['校验值','demo00000001'],['默认参数','手动触发；敏感参数：[已隐藏]']]))+
      app.panel('默认数据湖',app.kv([['目标名称','示例默认数据湖'],['Writer 类型','postgresqlwriter'],['Writer 可用','示例就绪'],['目标配置','示例就绪'],['数据源 ID','lake（示例）'],['运行提示','只展示静态配置；未验证实际环境']]))+
      app.panel('连接器能力','<p>当前运行时声明的能力和约束，不代表外部连接健康。</p>'+app.table(['连接器类型','版本','状态','能力','约束'],d.connectors.map(function(c){return [c.name,'v1（示例）','示例可用',c.capability,c.required];})))+
      app.panel('API 接入约定',app.kv([['约定版本','v1（示例）'],['连接器','HTTP API'],['默认 Reader','httpreader'],['同步模式','全量 / 增量（示例定义）'],['源类型','API']])+app.table(['认证方式','标识','说明','参数','状态'],d.authProviders.map(function(p){return [p[1],p[0],p[2],p[3]+' 项，其中敏感参数 '+p[4]+' 项','示例可用'];})))+app.notice,d.views.defaults[1]);
  };
  document.addEventListener('submit',function(e){if(e.target.id==='i-search-form'){e.preventDefault();app.query=document.querySelector('#i-search').value.trim();app.page=1;app.update();}});
  document.addEventListener('input',function(e){if(e.target.id==='i-search'&&app.view!=='overview'&&['database','api','file'].indexOf(app.view)<0){app.query=e.target.value.trim();app.page=1;app.update();}else if(e.target.id==='i-search'&&!e.target.value){app.query='';app.page=1;app.update();}});
  document.addEventListener('change',function(e){
    if(e.target.id==='i-page-size'){app.size=Number(e.target.value);app.page=1;app.update();}
    if(['i-lifecycle','i-health','i-filter'].indexOf(e.target.id)>=0){if(e.target.id==='i-health')app.health=e.target.value;else app.filter=e.target.value;app.page=1;app.update();}
    if(e.target.id==='review-state')app.syncLock();
  });
  document.addEventListener('click',function(e){
    var b=e.target.closest('[data-i-action],[data-i-page],[data-i-sort]');if(!b)return;if(b.disabled){e.preventDefault();return;}
    if(b.hasAttribute('data-i-page')){app.page+=Number(b.dataset.iPage);app.update();}
    if(b.hasAttribute('data-i-sort')){app.ascending=app.sort===b.dataset.iSort?!app.ascending:true;app.sort=b.dataset.iSort;app.page=1;app.update();}
    if(b.dataset.iAction==='refresh')ui.toast('已重新展示当前本地示例，未读取后台');
    if(b.dataset.iAction==='create-plan'&&!app.locked())app.go('wizard',{kind:b.dataset.kind});
    if(b.dataset.iAction==='task-detail')app.go('detail',{id:b.dataset.id});
  });
  window.DTS_I=app;
}());
