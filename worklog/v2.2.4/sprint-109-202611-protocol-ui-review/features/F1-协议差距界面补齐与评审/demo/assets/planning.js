(function () {
  'use strict';
  if (window.DTS_DEMO.page !== 'planning') return;
  var params = new URLSearchParams(location.search);
  var view = params.get('view') || (params.get('pg')==='PG-121'?'layers':params.has('pg')?'subjects':'business-domains');
  var titles = {'business-domains':'业务分类与数据域',processes:'业务过程',layers:'数仓分层',marts:'数据集市',subjects:'主题域'};
  if (!titles[view]) view = 'business-domains';
  var esc = function (s) { return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) { return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]; }); };
  var records = {
    categories:[{code:'DEMO_BIZ',name:'示例业务分类',owner:'示例负责人',description:'业务分类用于组织数据域与数据集市'},{code:'DEMO_SUPPORT',name:'示例支撑分类',owner:'示例负责人',description:'独立业务分类示例'}],
    'business-domains':[{code:'DEMO_ORDER',name:'示例订单域',parent:'示例业务分类',owner:'示例负责人',description:'订单相关业务数据'},{code:'DEMO_CUSTOMER',name:'示例客户域',parent:'示例业务分类',owner:'示例负责人',description:'客户相关业务数据'},{code:'DEMO_RESOURCE',name:'示例资源域',parent:'示例支撑分类',owner:'示例负责人',description:'资源相关业务数据'}],
    processes:[{code:'ORDER_ACCEPT',name:'示例订单受理',parent:'示例订单域',status:'已确认',description:'受理订单并记录业务事实'},{code:'CUSTOMER_REGISTER',name:'示例客户登记',parent:'示例客户域',status:'未确认',description:'登记客户信息'},{code:'RESOURCE_OLD',name:'示例历史资源登记',parent:'示例资源域',status:'已停用',description:'保留历史标识与引用'}],
    layers:[{code:'ODS_RAW',name:'原始接入层',group:'贴源层',system:'ODS_RAW',model:'仅规划展示',responsibility:'源数据接入',prefix:'ods_',origin:'内置'},{code:'ODS_STANDARDIZED',name:'标准化接入层',group:'贴源层',system:'ODS_STANDARDIZED',model:'仅规划展示',responsibility:'标准化接入',prefix:'ods_',origin:'内置'},{code:'STG',name:'技术过渡层',group:'贴源层',system:'STG',model:'仅规划展示',responsibility:'临时接入',prefix:'stg_',origin:'内置'},{code:'DWD',name:'明细事实 / 维度层',group:'公共层',system:'DWD',model:'维度 / 维度表 / 明细表',responsibility:'公共明细加工',prefix:'dim_ / dwd_',origin:'内置'},{code:'DWS',name:'汇总数据层',group:'公共层',system:'DWS',model:'汇总表',responsibility:'公共汇总加工',prefix:'dws_',origin:'内置'},{code:'ADS',name:'应用数据层',group:'应用层',system:'ADS',model:'应用表 / 维度表',responsibility:'应用加工',prefix:'ads_',origin:'内置'},{code:'DEMO_ADS',name:'示例自定义应用层',group:'应用层',system:'ADS',model:'应用表',responsibility:'示例业务应用',prefix:'demo_',origin:'自定义'}],
    marts:[{code:'DEMO_MART',name:'示例业务集市',parent:'示例业务分类',owner:'示例负责人',description:'面向示例业务分析',status:'已确认'},{code:'DEMO_DRAFT',name:'示例待确认集市',parent:'示例支撑分类',owner:'示例负责人',description:'用于评审草稿确认流程',status:'草稿'},{code:'DEMO_RETIRED',name:'示例退役集市',parent:'示例支撑分类',owner:'示例负责人',description:'保留历史引用',status:'已退役'}],
    subjects:[{code:'DEMO_ORDER_ANALYSIS',name:'示例订单分析',parent:'示例业务集市',description:'分析订单受理情况',status:'已确认'},{code:'DEMO_DRAFT_ANALYSIS',name:'示例待确认主题域',parent:'示例待确认集市',description:'用于评审主题域确认流程',status:'草稿'},{code:'DEMO_OLD_ANALYSIS',name:'示例退役主题域',parent:'示例退役集市',description:'保留历史引用',status:'已退役'}]
  };
  var columns = {
    'business-domains':[['code','编码'],['name','名称'],['parent','上级分类'],['owner','负责人'],['description','说明']],
    processes:[['code','过程编码'],['name','过程名称'],['parent','数据域'],['status','状态'],['description','业务定义']],
    layers:[['code','分层编码'],['name','分层名称'],['group','分层归属'],['system','所属系统类型'],['model','模型类型'],['responsibility','加工责任'],['prefix','命名前缀'],['origin','来源']],
    marts:[['code','集市编码'],['name','集市名称'],['parent','业务分类'],['owner','负责人'],['status','状态']],
    subjects:[['code','主题域编码'],['name','主题域名称'],['parent','数据集市'],['description','用途说明'],['status','状态']]
  };
  var descriptions = {'business-domains':'维护全局业务分类与数据域，供建模、资产、指标和质量管理共用。',processes:'维护数据域内的业务活动，保持业务过程的稳定标识。',layers:'维护平台数仓分层规范；内置分层由平台维护，自定义分层可新增和删除。',marts:'面向消费场景维护数据集市，并关联所属业务分类。',subjects:'在数据集市内维护主题域，说明分析用途。'};
  var subjectOffsets = {};
  var selected = '', phrase = '', current = 1, size = 10, sortKey = '', ascending = true, dirty = false, usedLayerCodes = records.layers.map(function(r){return r.code;});
  var page = document.querySelector('main.content');
  page.querySelector('h1').textContent = titles[view];
  page.querySelector('.page-head p').textContent = descriptions[view];
  page.querySelector('.head-actions').innerHTML = '<button data-planning-refresh>刷新</button>' + (view === 'business-domains' ? '<button data-planning-new="categories">新建业务分类</button><button class="primary" data-planning-new="business-domains">新建数据域</button>' : '<button class="primary" data-planning-new="'+view+'">新建'+titles[view]+'</button>');
  var business = page.querySelector('.business-view');
  business.innerHTML = '<div class="planning-layout'+(view==='business-domains'?' with-tree':'')+'"><section id="planning-scope" class="card"'+(view==='business-domains'?'':' hidden')+'></section><section class="card planning-area"><div id="planning-filters" class="toolbar"></div><div class="table-wrap"><table id="planning-table"><thead></thead><tbody></tbody></table></div><div id="planning-pager" class="pager"></div><div id="planning-result" class="state-feedback" aria-live="polite"></div></section></div>';
  var crumb=document.querySelector('.breadcrumbs');if(crumb)crumb.textContent='数据平台 / 数仓规划 / '+titles[view];
  document.title = titles[view]+' · DTS界面评审';
  window.DTS_DEMO.pages.planning = Object.assign({},window.DTS_DEMO.pages.planning,{title:titles[view],route:'/data-architecture?view='+view,mode:'完整保留现有数仓规划五个视图；本地示例不连接后台'});
  document.querySelectorAll('[data-planning-view]').forEach(function (link) {
    link.classList.toggle('active',link.dataset.planningView===view);
    if(link.classList.contains('active')&&link.closest('.nav-group'))link.closest('.nav-group').open=true;
  });
  function scope() {
    var host = document.querySelector('#planning-scope');
    host.innerHTML = '<div class="card-header"><h2>业务分类</h2><button class="text-button" data-planning-category="">全部数据域</button></div><div class="table-wrap"><table><thead><tr><th>分类名称</th><th>编码</th><th>数据域</th><th>操作</th></tr></thead><tbody>'+records.categories.map(function (r) {return '<tr data-planning-category-row="'+esc(r.name)+'" class="'+(selected===r.name?'planning-selected':'')+'"><td><button class="text-button" data-planning-category="'+esc(r.name)+'">'+esc(r.name)+'</button></td><td>'+esc(r.code)+'</td><td>'+records['business-domains'].filter(function(d){return d.parent===r.name;}).length+'</td><td><button class="text-button" data-planning-edit="categories" data-code="'+esc(r.code)+'" aria-label="编辑'+esc(r.name)+'">编辑</button></td></tr>';}).join('')+'</tbody></table></div><p class="small muted">点击分类只看它下面的数据域。分类组织数据域；业务过程归属数据域。分类本身不能作为模型的数据域。</p>';

  }
  function filters() {
    var parents = view==='processes' ? records['business-domains'] : view==='subjects' ? records.marts : [];
    document.querySelector('#planning-filters').innerHTML = '<input id="planning-search" data-search aria-label="搜索名称、编码或说明" placeholder="搜索名称、编码或说明" value="'+esc(phrase)+'">'+(parents.length?'<label class="sr-only" for="planning-parent">'+(view==='subjects'?'所属数据集市':'数据域')+'</label><select id="planning-parent" data-filter><option value="">'+(view==='subjects'?'全部数据集市':'全部数据域')+'</option>'+parents.map(function(r){return '<option'+(selected===r.name?' selected':'')+'>'+esc(r.name)+'</option>';}).join('')+'</select>':'')+'<span class="grow"></span><button data-planning-reset>重置</button>';
  }
  function rows() {
    var cols=columns[view], table=document.querySelector('#planning-table');
    var filtered=records[view].filter(function(r){return (!selected||r.parent===selected)&&Object.keys(r).some(function(k){return String(r[k]).toLowerCase().indexOf(phrase.toLowerCase())>=0;});});
    if(sortKey)filtered.sort(function(a,b){return String(a[sortKey]).localeCompare(String(b[sortKey]),'zh-CN')*(ascending?1:-1);});
    var pages=Math.max(1,Math.ceil(filtered.length/size));current=Math.min(current,pages);
    var visible=filtered.slice((current-1)*size,current*size), group='';
    table.querySelector('thead').innerHTML='<tr>'+cols.map(function(c){return '<th>'+(view==='layers'?esc(c[1]):'<button class="text-button" data-planning-sort="'+c[0]+'">'+esc(c[1])+(sortKey===c[0]?(ascending?' ↑':' ↓'):'')+'</button>')+'</th>';}).join('')+'<th>操作</th></tr>';
    table.querySelector('tbody').innerHTML=visible.map(function(r){
      var prefix='';
      if(view==='layers'&&group!==r.group){group=r.group;prefix='<tr class="planning-group"><th colspan="9">'+esc(group)+'</th></tr>';}
      var immutable=r.status==='已退役'||r.status==='已停用'||view==='layers';
      var actions='<button class="text-button" data-planning-edit="'+view+'" data-code="'+esc(r.code)+'">'+(immutable?'查看':'编辑')+'</button>';
      if(view==='processes')actions+=' <button class="text-button" data-planning-transition="停用" data-code="'+esc(r.code)+'"'+(r.status==='已停用'?' disabled':'')+'>'+(r.status==='已停用'?'已停用':'停用')+'</button>';
      if(view==='layers')actions+=r.origin==='内置'?' <button disabled title="内置分层由平台维护，不可删除">内置</button>':' <button class="text-button" data-planning-transition="删除" data-code="'+esc(r.code)+'">删除</button>';
      return prefix+'<tr data-planning-record="'+esc(r.code)+'">'+cols.map(function(c){return '<td>'+(c[0]==='status'?'<span class="status'+(r.status==='已确认'?' ok':'')+'">'+esc(r[c[0]])+'</span>':esc(r[c[0]]))+'</td>';}).join('')+'<td class="actions">'+actions+'</td></tr>';
    }).join('')||'<tr><td colspan="'+(cols.length+1)+'"><div class="review-empty">没有匹配的记录，请调整筛选。</div></td></tr>';
    document.querySelector('#planning-pager').innerHTML='<span>共 '+filtered.length+' 条</span><button data-planning-page="-1"'+(current===1?' disabled':'')+' aria-label="上一页">‹</button><span class="page-current">'+current+'</span><button data-planning-page="1"'+(current===pages?' disabled':'')+' aria-label="下一页">›</button><select id="planning-size" data-page-size aria-label="每页条数">'+[10,20,50,100].map(function(n){return '<option'+(size===n?' selected':'')+'>'+n+'</option>';}).join('')+'</select>';
  }
  function fieldsFor(kind) {
    if(kind==='categories')return [['code','业务分类编码','text',true],['name','业务分类名称','text',true],['owner','负责人','text'],['description','说明','textarea']];
    if(kind==='business-domains')return [['code','数据域编码','text',true],['name','数据域名称','text',true],['parent','所属业务分类',records.categories.map(function(r){return r.name;}),true],['owner','负责人','text'],['description','说明','textarea']];
    if(kind==='processes')return [['code','英文缩写（过程编码）','text',true],['name','中文名称','text',true],['parent','数据域',records['business-domains'].map(function(r){return r.name;}),true],['description','业务定义','textarea']];
    if(kind==='layers')return [['code','分层编码','text',true],['name','分层名称','text',true],['group','分层归属','text'],['system','所属系统类型',['ODS_RAW','ODS_STANDARDIZED','STG','DWD','DWS','ADS'],true],['model','模型类型','text'],['responsibility','加工责任','textarea'],['prefix','命名前缀','text']];
    if(kind==='marts')return [['code','英文缩写','text',true],['name','中文名称','text',true],['parent','业务分类',records.categories.map(function(r){return r.name;}),true],['description','用途说明','textarea',true]];
    return [['code','主题域编码','text',true],['name','主题域名称','text',true],['parent','数据集市',records.marts.filter(function(r){return r.status!=='已退役';}).map(function(r){return r.name;}),true],['description','用途说明','textarea']];
  }
  function edit(kind,code,initialMart) {
    dirty=false;
    var ui=window.DTS_UI, record=code?records[kind].find(function(r){return r.code===code;}):null;
    if(!record&&ui.isLocked()){ui.toast('当前示例角色不能维护规划',true);return;}
    var readOnly=ui.isLocked()||initialMart&&records.marts.find(function(m){return m.code===initialMart;}).status==='已退役'||record&&(record.status==='已退役'||record.status==='已停用'||kind==='layers');
    var fields=fieldsFor(kind), name=kind==='categories'?'业务分类':kind==='business-domains'?'数据域':titles[kind];
    var html='<p class="small muted">本地示例；刷新页面后恢复初始记录。</p><form id="planning-form" data-kind="'+kind+'" data-mart="'+esc(initialMart||'')+'" data-code="'+esc(code||'')+'"><div class="form-grid">'+fields.map(function(f,i){
      var value=record?record[f[0]]||'':f[0]==='parent'?(initialMart?records.marts.find(function(m){return m.code===initialMart;}).name:selected):'';
      if(kind==='layers'&&!record){if(f[0]==='system')value='ODS_RAW';if(f[0]==='group')value='贴源层';if(f[0]==='model')value='仅规划展示';}
      var locked=readOnly||initialMart&&f[0]==='parent'||kind==='layers'&&(f[0]==='group'||f[0]==='model')||record&&(f[0]==='code'||kind==='processes'&&f[0]==='parent');
      var attrs=' id="planning-field-'+i+'" name="'+f[0]+'"'+(locked?' disabled':'')+(f[3]?' required':'');
      var control;
      if(record&&Array.isArray(f[2])&&value&&f[2].indexOf(value)<0)f[2]=f[2].concat([value]);
      if(Array.isArray(f[2]))control='<select'+attrs+'><option value="">请选择</option>'+f[2].map(function(v){return '<option'+(v===value?' selected':'')+'>'+esc(v)+'</option>';}).join('')+'</select>';
      else if(f[2]==='textarea')control='<textarea'+attrs+'>'+esc(value)+'</textarea>';
      else control='<input type="text"'+attrs+' value="'+esc(value)+'"'+(f[0]==='code'&&(kind==='marts'||kind==='subjects'||kind==='layers')?' pattern="[A-Za-z][A-Za-z0-9_]{1,63}" title="2～64位字母、数字或下划线，以字母开头；小写保存时转大写"':'')+'>';
      return '<div class="field'+(f[2]==='textarea'?' wide':'')+'"><label for="planning-field-'+i+'"'+(f[3]?' class="required"':'')+'>'+esc(f[1])+'</label>'+control+'</div>';
    }).join('')+'</div><div id="planning-form-error" role="alert" class="field-error"></div></form>';
    if(record&&record.status)html+='<p>状态：<strong>'+esc(record.status)+'</strong></p>';
    if(kind==='marts'&&record){var subjectList=records.subjects.filter(function(r){return r.parent===record.name;}),subjectOffset=subjectOffsets[record.code]||0;subjectOffset=Math.min(subjectOffset,Math.max(0,Math.floor((subjectList.length-1)/30)*30));subjectOffsets[record.code]=subjectOffset;html+='<section class="planning-mart-subjects" aria-label="集市分析主题"><h3>分析主题（原主题域）</h3><p class="small muted">分析主题描述本集市的分析用途，业务归属继续引用数据域。</p><div class="toolbar"><button data-planning-subject-new="'+esc(record.code)+'"'+(readOnly?' disabled':'')+'>新建分析主题</button><button data-planning-subject-refresh>刷新分析主题</button></div>'+subjectList.slice(subjectOffset,subjectOffset+30).map(function(r){return '<div class="list-line"><button class="text-button" data-planning-subject="'+esc(r.code)+'" data-mart="'+esc(record.code)+'">'+esc(r.name)+' · '+esc(r.code)+'</button><span class="status">'+esc(r.status)+'</span></div>';}).join('')+'<nav aria-label="分析主题分页"><button data-planning-subject-page="-30" data-mart="'+esc(record.code)+'"'+(subjectOffset===0?' disabled':'')+'>上一页主题</button><span>第 '+(Math.floor(subjectOffset/30)+1)+' 页</span><button data-planning-subject-page="30" data-mart="'+esc(record.code)+'"'+(subjectOffset+30>=subjectList.length?' disabled':'')+'>下一页主题</button></nav></section>';}

    var footer=(initialMart?'<button data-planning-return-mart="'+esc(initialMart)+'">返回主题列表</button>':'')+'<button data-close-drawer>关闭</button>';
    if(!readOnly)footer+='<button class="primary" form="planning-form" type="submit">'+(record?'保存':'新建')+name+'</button>';
    if(record&&!readOnly&&(kind==='categories'||kind==='business-domains'))footer+='<button data-planning-transition="删除" data-kind="'+kind+'" data-code="'+esc(code)+'">删除</button>';
    if(record&&!readOnly&&(kind==='marts'||kind==='subjects'))footer+=(record.status==='草稿'?'<button data-planning-transition="确认发布" data-kind="'+kind+'" data-code="'+esc(code)+'">确认发布</button>':'')+(record.status==='已确认'?'<button data-planning-transition="退役" data-kind="'+kind+'" data-code="'+esc(code)+'">退役</button>':'');
    ui.drawer((readOnly?'查看':record?'编辑':'新建')+name,html,footer,true);
  }
  scope();filters();rows();
  document.addEventListener('click',function(event){
    var button=event.target.closest('[data-planning-new],[data-planning-edit],[data-planning-category],[data-planning-category-row],[data-planning-transition],[data-planning-page],[data-planning-reset],[data-planning-refresh],[data-planning-sort],[data-planning-subject-new],[data-planning-subject],[data-planning-return-mart],[data-planning-subject-refresh],[data-planning-subject-page]');if(!button||button.disabled)return;
    if(button.hasAttribute('data-planning-subject-new'))edit('subjects',null,button.dataset.planningSubjectNew);
    else if(button.hasAttribute('data-planning-subject'))edit('subjects',button.dataset.planningSubject,button.dataset.mart);
    else if(button.hasAttribute('data-planning-return-mart'))edit('marts',button.dataset.planningReturnMart);
    else if(button.hasAttribute('data-planning-subject-page')){subjectOffsets[button.dataset.mart]=(subjectOffsets[button.dataset.mart]||0)+Number(button.dataset.planningSubjectPage);edit('marts',button.dataset.mart);}
    else if(button.hasAttribute('data-planning-subject-refresh'))window.DTS_UI.toast('当前展示本地分析主题示例，未读取后台');
    else if(button.hasAttribute('data-planning-sort')){ascending=sortKey===button.dataset.planningSort?!ascending:true;sortKey=button.dataset.planningSort;rows();}
    else if(button.hasAttribute('data-planning-new'))edit(button.dataset.planningNew);
    else if(button.hasAttribute('data-planning-edit'))edit(button.dataset.planningEdit,button.dataset.code);
    else if(button.hasAttribute('data-planning-category')||button.hasAttribute('data-planning-category-row')){selected=button.hasAttribute('data-planning-category')?button.dataset.planningCategory:button.dataset.planningCategoryRow;current=1;scope();rows();}
    else if(button.hasAttribute('data-planning-page')){current+=Number(button.dataset.planningPage);rows();}
    else if(button.hasAttribute('data-planning-reset')){selected='';phrase='';current=1;scope();filters();rows();}
    else if(button.hasAttribute('data-planning-refresh'))window.DTS_UI.toast('已重新展示当前本地示例；未读取后台');
    else if(button.hasAttribute('data-planning-transition')){
      if(window.DTS_UI.isLocked())return window.DTS_UI.toast('当前示例角色不能维护规划',true);
      var kind=button.dataset.kind||view, row=records[kind].find(function(r){return r.code===button.dataset.code;}), action=button.dataset.planningTransition;
      if(!row||row.status==='已退役'||row.status==='已停用'||kind==='layers'&&row.origin==='内置')return;
      if(action==='删除'&&(kind==='categories'&&records['business-domains'].concat(records.marts).some(function(r){return r.parent===row.name;})||kind==='business-domains'&&records.processes.some(function(r){return r.parent===row.name;}))){window.DTS_UI.toast('存在下级或关联对象，请先处理引用；示例记录未删除',true);return;}
      var body='<p>'+esc(action)+'“'+esc(row.name)+'”？'+(action==='停用'||action==='退役'?'稳定标识和历史引用继续保留。':'')+'</p><p class="small muted">仅修改本页示例记录。</p>';
      window.DTS_UI.drawer('确认'+action,body,'<button data-close-drawer>取消</button><button class="primary" id="planning-confirm-action">确认'+esc(action)+'</button>');
      document.querySelector('#planning-confirm-action').addEventListener('click',function(){
        if(window.DTS_UI.isLocked())return;
        if(action==='删除'){records[kind]=records[kind].filter(function(r){return r!==row;});if(selected===row.name)selected='';}else row.status=action==='确认发布'?'已确认':action==='停用'?'已停用':'已退役';
        dirty=false;window.DTS_UI.closeDrawer();scope();rows();window.DTS_UI.toast('示例记录已'+action+'；未提交后台');
      });
    }
  });
  document.addEventListener('input',function(e){if(e.target.id==='planning-search'){phrase=e.target.value.trim();current=1;rows();}});
  document.addEventListener('change',function(e){if(e.target.id==='planning-parent'){selected=e.target.value;current=1;rows();}if(e.target.id==='planning-size'){size=Number(e.target.value);current=1;rows();}});
  document.addEventListener('submit',function(e){
    if(e.target.id!=='planning-form')return;e.preventDefault();if(window.DTS_UI.isLocked())return;
    var form=e.target, kind=form.dataset.kind, old=records[kind].find(function(r){return r.code===form.dataset.code;}), next=Object.assign({},old||{});
    form.querySelectorAll('[name]').forEach(function(input){next[input.name]=input.value.trim();});
    if(kind==='marts'||kind==='subjects'||kind==='layers')next.code=next.code.toUpperCase();
    if(kind==='layers'&&!old&&usedLayerCodes.indexOf(next.code)>=0){document.querySelector('#planning-form-error').textContent='分层编码已存在或曾被使用，已删除编码不能复用。';return;}
    if(kind==='layers')next.prefix=next.prefix.toLowerCase();
    if(kind==='layers'&&next.prefix&&!/^[a-z][a-z0-9_]{0,63}$/.test(next.prefix)){document.querySelector('#planning-form-error').textContent='命名前缀只能包含小写字母、数字和下划线，且不能以数字开头。';return;}
    if(!next.code||!next.name||kind!=='categories'&&kind!=='layers'&&!next.parent||kind==='marts'&&!next.description){document.querySelector('#planning-form-error').textContent='请补齐必填字段。';return;}
    if(records[kind].some(function(r){return r!==old&&r.code===next.code;})){document.querySelector('#planning-form-error').textContent='编码已存在，请使用其他编码。';return;}
    if(old&&old.name!==next.name){Object.keys(records).forEach(function(k){records[k].forEach(function(r){if(r.parent===old.name)r.parent=next.name;});});if(selected===old.name)selected=next.name;}
    if(!old){if(kind==='marts'||kind==='subjects')next.status='草稿';if(kind==='marts')next.owner='示例负责人';if(kind==='processes')next.status='未确认';if(kind==='layers'){next.origin='自定义';usedLayerCodes.push(next.code);}records[kind].push(next);}else Object.assign(old,next);
    var returnMart=form.dataset.mart;dirty=false;window.DTS_UI.closeDrawer();scope();filters();rows();if(returnMart)edit('marts',returnMart);window.DTS_UI.toast('已保存本地示例；未提交后台');
  });
  document.addEventListener('input',function(e){if(e.target.closest('#planning-form'))dirty=true;});
  document.addEventListener('change',function(e){
    if(e.target.id==='review-state'){document.querySelectorAll('[data-planning-new],[data-planning-transition]').forEach(function(b){b.disabled=['disabled','permission','loading'].indexOf(e.target.value)>=0||b.textContent==='已停用';});return;}
    if(!e.target.closest('#planning-form'))return;dirty=true;
    if(e.target.name==='system'){
      var system=e.target.value, form=e.target.form;
      form.elements.group.value=system==='DWD'||system==='DWS'?'公共层':system==='ADS'?'应用层':'贴源层';
      form.elements.model.value=system==='DWD'?'维度 / 维度表 / 明细表':system==='DWS'?'汇总表':system==='ADS'?'应用表 / 维度表':'仅规划展示';
    }
  });
  document.addEventListener('click',function(e){
    if(!dirty||!document.querySelector('#planning-form'))return;
    if(e.target.closest('[data-close-drawer],[data-planning-return-mart],[data-planning-subject-new],[data-planning-subject],.sidebar a,.planning-module-links a')||e.target.classList.contains('drawer-shade')){
      if(!window.confirm('规划修改尚未保存，确认放弃并关闭？')){e.preventDefault();e.stopImmediatePropagation();}else dirty=false;
    }
  },true);
  document.addEventListener('keydown',function(e){if(e.key==='Escape'&&dirty&&document.querySelector('#planning-form')){if(!window.confirm('规划修改尚未保存，确认放弃并关闭？')){e.preventDefault();e.stopImmediatePropagation();}else dirty=false;}},true);

}());
