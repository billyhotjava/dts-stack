(function(){
  'use strict';
  var a=window.DTS_I;if(!a)return;var d=a.data,e=a.e,ui=window.DTS_UI;
  function mut(text,action,id,disabled){return '<button type="button" data-i-mutate data-i-action="'+action+'"'+(id?' data-id="'+e(id)+'"':'')+(disabled?' disabled data-i-disabled="true"':'')+'>'+e(text)+'</button>';}
  function connector(id){return d.connectors.find(function(c){return c.id===id;});}
  function profile(id){return d.connections.find(function(c){return c.id===id;});}
  function findText(values){return !a.query||values.join(' ').toLowerCase().indexOf(a.query.toLowerCase())>=0;}
  a.renderers.connections=function(){
    a.setPage('连接管理','统一管理数据库、API 与文件的托管连接。','<button data-i-action="refresh">刷新</button>'+mut('新建连接','connection-new'),a.panel('数据源连接','<div class="toolbar"><input data-search id="i-search" aria-label="搜索连接" placeholder="搜索名称、连接器或地址"><select data-filter id="i-filter" aria-label="连接类型"><option value="">全部类型</option><option value="database">数据库</option><option value="api">API</option><option value="file">文件</option></select></div><div id="i-list"></div>'+a.notice)+a.panel('接入适配评审','<button data-open="connection">查看协议接入范围</button><p class="small muted">保留原适配事项；连接、数据库版本和驱动组合仍需实际联调，示例不表示兼容性已验证。</p>'),d.views.connections[1]);
    a.update=connectionRows;a.update();
    if(a.params.get('create')==='1'){a.params.delete('create');openProfile(null,a.params.get('connectorKey')||'postgresql');}
  };
  function connectionRows(){
    var rows=d.connections.filter(function(r){return (!a.filter||r.kind===a.filter)&&findText([r.name,r.type,r.connector,r.endpoint,r.dept]);});
    a.list(['名称','类型','连接器','地址 / JDBC','归属部门','状态','最近验证','操作'].map(function(t){return {title:t};}),rows.map(function(r){var c=connector(r.connector);return {id:r.id,cells:[a.button(r.name,'connection-detail',r.id),e({database:'数据库',api:'API',file:'文件'}[r.kind]),e(c?c.name:r.connector),e(r.endpoint),e(r.dept),'<span class="status">'+e(r.status)+'</span>',e(r.verified),a.button('测试','connection-test',r.id)+a.button('详情','connection-detail',r.id)+mut('编辑','connection-edit',r.id,r.managed)+mut('删除','connection-delete',r.id,r.managed)]};}));
    document.querySelectorAll('[data-i-disabled]').forEach(function(b){b.title='系统管理的默认数据湖不能在此编辑或删除';});
  }
  a.renderers.connection=function(){
    var r=profile(a.params.get('id'));
    if(!r)return a.setPage('连接详情','示例记录不存在或已删除。','<button data-i-action="connections-back">返回列表</button>',a.panel('记录不可用','<p>返回列表查看当前连接。</p>'),d.views.connections[1]);
    var c=connector(r.connector);
    a.setPage(r.name,'连接详情','<button data-i-action="connections-back">返回列表</button><button data-i-action="refresh">刷新</button>'+a.button('测试连接','connection-test',r.id)+mut('编辑','connection-edit',r.id,r.managed)+mut('删除','connection-delete',r.id,r.managed),a.panel('基本信息',a.kv([['名称',r.name],['ID',r.id],['连接器',c?c.name:r.connector],['源类型',r.type],['默认引擎','Addax（示例）'],['归属部门',r.dept],['JDBC URL / API 地址',r.endpoint],['用户名',r.username||'—'],['是否含密钥',r.hasSecrets?'是（内容不回显）':'否'],['引擎版本','未验证'],['驱动版本',r.driverVersion||'未验证'],['连接状态',r.status],['心跳状态','未验证'],['心跳连续失败','未检查'],['最近测试耗时','未实际测试'],['最近验证时间',r.verified],['最近心跳时间','未检查'],['创建时间','示例记录'],['最近更新时间','示例记录'],['描述',r.description||'—'],['扩展配置',r.props||'未配置']]))+a.notice,d.views.connections[1]);
  };
  function specificFields(c,r){
    var fields=a.field('type','源类型',c.type,'text',{disabled:true});
    if(c.type==='API'){
      fields+=a.field('endpoint','API Base URL',r.endpoint||'','url',{required:true})+a.field('allowHttp','允许明文 HTTP',r.allowHttp||false,'checkbox')+a.field('reader','Reader 类型','httpreader','text',{disabled:true})+a.field('auth','鉴权方式',d.authProviders.map(function(p){return [p[0],p[1]];}),'select',{value:r.auth||'none'})+'<div id="i-auth-fields" class="form-grid wide"></div>';
      fields+=a.field('headers','默认请求头 JSON（可选）',r.headers||'','textarea')+a.field('request','请求策略 JSON',r.request||'','textarea')+a.field('rate','限流策略 JSON',r.rate||'','textarea')+a.field('tls','TLS 策略 JSON',r.tls||'','textarea');
      fields+='<div class="wide"><button type="button" data-i-action="connection-draft-test"'+(!r.id?' disabled data-i-disabled="true"':'')+'>'+(r.id?'测试已保存连接':'请先保存为托管连接')+'</button></div>';
    }else if(c.type==='FILE'){
      fields+=a.field('reader','Reader 类型',[['excelreader','Excel'],['txtfilereader','CSV / 文本']],'select',{value:r.reader||'excelreader'})+'<div class="wide"><button type="button" data-i-action="file-parse">上传 Excel/CSV 并解析</button><span class="small muted" id="i-parse-state">尚未选择文件</span></div>'+a.field('classification','源数据密级',['公开','内部','秘密','机密'],'select',{value:r.classification||'内部'});
    }else{
      fields+=a.field('driver','JDBC 驱动',[['','按连接器默认'],['driver-pg','postgresql-example.jar']],'select',{value:r.driver||''})+a.field('driverClass','驱动主类',r.driverClass||c.driverClass||'')+a.field('driverVersion','驱动文件/版本',r.driverVersion||'')+a.field('endpoint','JDBC URL',r.endpoint||'','text',{required:true})+a.field('username','用户名',r.username||'','text',{required:true})+a.field('secret',r.id?'密码（留空保持不变）':'密码','','password',{required:!r.id});
    }
    if(c.driver==='缺失')fields+='<p class="notice bad wide">缺少必需驱动，不能保存此连接。请先到驱动管理处理。</p>';
    return fields;
  }
  function authFields(){
    var form=document.querySelector('#i-profile-form'),value=form.elements.auth.value,r=profile(form.dataset.id)||{};
    document.querySelector('#i-auth-fields').innerHTML=(value==='basic'?a.field('authUser','认证用户名',r.authUser||'','text',{required:true}):'')+(value==='none'?'':a.field('authSecret',value==='basic'?'认证密码':'令牌','','password',{required:!form.dataset.id,note:form.dataset.id?'留空保持已有凭据不变；示例不回显内容':''}));
  }
  function openProfile(id,initial){
    if(a.locked())return ui.toast('当前示例角色不能维护连接',true);
    var r=id?profile(id):{},c=connector(initial||r.connector||'postgresql');if(!r||r.managed)return;
    ui.drawer(r.id?'编辑数据源':'新增数据源',a.notice+'<form id="i-profile-form" data-id="'+e(r.id||'')+'"><div class="form-grid">'+a.field('name','名称',r.name||'','text',{required:true})+a.field('connector','连接器',d.connectors.map(function(c){return [c.id,c.name];}),'select',{value:c.id,required:true})+'<div id="i-profile-specific" class="form-grid wide">'+specificFields(c,r)+'</div>'+a.field('description','描述',r.description||'','textarea')+a.field('dept','归属部门',['示例部门','示例二部'],'select',{value:r.dept||'示例部门'})+a.field('props','扩展配置 JSON（可选）',r.props||'','textarea')+'</div><div class="field-error" id="i-profile-error" role="alert"></div></form>','<button data-i-action="connection-draft-test"'+(c.category==='数据库'?'':' hidden')+'>测试连接</button>'+'<button data-close-drawer>取消</button><button class="primary" form="i-profile-form" type="submit"'+(c.driver==='缺失'?' disabled':'')+'>保存本地示例</button>',true);
    if(c.type==='API')authFields();
  }
  function saveProfile(form){
    if(a.locked())return;var values={},id=form.dataset.id,r=id?profile(id):null,c=connector(form.elements.connector.value);
    if(c.driver==='缺失'||r&&r.managed)return;
    form.querySelectorAll('[name]').forEach(function(input){if(input.type!=='password')values[input.name]=input.type==='checkbox'?input.checked:input.value.trim();});
    var error='';
    ['headers','request','rate','tls','props'].forEach(function(k){
      if(!values[k])return;var parsed;
      try{parsed=JSON.parse(values[k]);}catch(cause){error='请将 JSON 配置填写为有效的对象。';return;}
      if(parsed===null||Array.isArray(parsed)||typeof parsed!=='object')error='JSON 配置必须是对象。';
      // Configuration editors are a UI input boundary: report parse errors here, retain the form.
    });
    if(c.type==='API'&&!/^https?:\/\//i.test(values.endpoint))error='API Base URL 仅支持 HTTP 或 HTTPS。';
    if(error){document.querySelector('#i-profile-error').textContent=error;return;}
    var next={id:id||'DEMO_CONNECTION_'+(d.connections.length+1),name:values.name,kind:c.category==='API'?'api':c.category==='文件'?'file':'database',connector:c.id,type:c.type,endpoint:values.endpoint||'—',username:values.username||'',dept:values.dept,description:values.description,props:values.props,headers:values.headers,request:values.request,rate:values.rate,tls:values.tls,auth:values.auth,authUser:values.authUser,allowHttp:values.allowHttp,reader:values.reader,classification:values.classification,driver:values.driver,driverClass:values.driverClass,driverVersion:values.driverVersion,status:'未验证',verified:'—',hasSecrets:Boolean(form.querySelector('input[type=password]')&&Array.from(form.querySelectorAll('input[type=password]')).some(function(x){return x.value;}))||Boolean(r&&r.hasSecrets)};
    form.querySelectorAll('input[type=password]').forEach(function(input){input.value='';});
    if(r)Object.assign(r,next);else d.connections.push(next);
    ui.closeDrawer();if(a.view==='connection')a.render();else connectionRows();ui.toast('本地连接示例已保存，未测试或提交后台；凭据内容不保留');
  }
  a.renderers.connectors=function(){
    a.setPage('数据接入基础 / 连接器目录','按连接器配置要求创建托管连接。','<a class="button" href="connections.html?create=1">创建数据源</a><button data-i-action="refresh">刷新</button>'+mut('同步内置','catalog-seed'),a.panel('连接器目录','<div class="toolbar"><label>分类<select data-filter id="i-filter">'+['全部','数据库','文件','API','流式'].map(function(t,i){return '<option value="'+(i?t:'')+'">'+t+'</option>';}).join('')+'</select></label><span>共 '+d.connectors.length+' 个（示例目录）</span></div><div id="i-catalog-feedback" class="state-feedback" aria-live="polite"></div><div id="i-list"></div>'+a.notice),d.views.connectors[1]);
    a.update=catalogRows;a.update();
  };
  function catalogRows(){a.list(['连接器','分类','源类型','默认引擎','能力','驱动','目录状态','更新时间','操作'].map(function(t){return {title:t};}),d.connectors.filter(function(c){return !a.filter||c.category===a.filter;}).map(function(c){return {id:c.id,cells:[a.button(c.name,'catalog-detail',c.id),e(c.category),e(c.type),e(c.engine),e(c.capability),e(c.driver),'示例启用','2026-11-11（示例）','<a class="button'+(c.driver==='缺失'?' disabled':'')+'" '+(c.driver==='缺失'?'aria-disabled="true" title="缺少必需驱动"':'href="connections.html?create=1&amp;connectorKey='+c.id+'"')+'>创建数据源</a>'+a.button('配置要求','catalog-detail',c.id)]};}));}
  a.renderers.drivers=function(){
    a.setPage('数据接入基础 / JDBC 驱动库','维护驱动文件和元信息。','<button data-i-action="refresh">刷新</button>'+mut('上传驱动','driver-upload'),a.panel('驱动资产','<p class="small muted">默认驱动目录：services/dts-platform/drivers</p><div id="i-list"></div>'+a.notice),d.views.drivers[1]);a.update=driverRows;a.update();
  };
  function driverRows(){a.list(['JAR 文件','驱动主类','版本号','JDK','路径','状态','更新时间','操作'].map(function(t){return {title:t};}),d.drivers.map(function(r){return {id:r.id,cells:[e(r.file),e(r.driverClass||'—'),e(r.version||'—'),e(r.jdk||'—'),e(r.path),e(r.status),'示例记录',a.button('查看详情','driver-detail',r.id)+'<button disabled title="当前驱动接口未开放独立校验动作">校验</button>'+mut('编辑','driver-edit',r.id)+'<button disabled title="当前驱动接口未开放启用动作">启用</button><button disabled title="当前驱动接口未开放禁用动作">禁用</button>'+mut('删除','driver-delete',r.id)]};}));}
  document.addEventListener('change',function(event){
    if(event.target.closest('#i-profile-form')&&event.target.name==='connector'){
      var form=event.target.form,c=connector(event.target.value);document.querySelector('#i-profile-specific').innerHTML=specificFields(c,{id:form.dataset.id});
      document.querySelector('.drawer-footer button[type=submit]').disabled=c.driver==='缺失';document.querySelector('.drawer-footer [data-i-action=connection-draft-test]').hidden=c.category!=='数据库';if(c.type==='API')authFields();
    }
    if(event.target.closest('#i-profile-form')&&event.target.name==='auth')authFields();
    if(event.target.closest('#i-profile-form')&&event.target.name==='driver'){var form=event.target.form,driver=d.drivers.find(function(r){return r.id===event.target.value;});if(driver){form.elements.driverClass.value=driver.driverClass;form.elements.driverVersion.value=driver.version;}}
  });
  document.addEventListener('submit',function(event){
    if(event.target.id==='i-profile-form'){event.preventDefault();saveProfile(event.target);}
    if(event.target.id==='i-driver-form'){
      event.preventDefault();if(a.locked())return;var form=event.target,r=d.drivers.find(function(r){return r.id===form.dataset.id;});
      if(r){r.driverClass=form.elements.driverClass.value;r.version=form.elements.version.value;r.jdk=form.elements.jdk.value;}
      else {var file=form.elements.file.files[0];if(!/\.jar$/i.test(file.name)){document.querySelector('#i-driver-error').textContent='请选择 JAR 文件；本稿不上传或校验文件内容。';return;}d.drivers.push({id:'DEMO_DRIVER_'+(d.drivers.length+1),file:file.name,driverClass:'',version:'',jdk:'',path:'尚未上传',status:'仅选择文件（示例）',missing:false});}
      ui.closeDrawer();driverRows();ui.toast('驱动元信息已在本地示例中更新，未上传或校验真实文件');
    }
  });
  document.addEventListener('click',function(event){
    var b=event.target.closest('[data-i-action]');if(!b||b.disabled)return;var action=b.dataset.iAction,id=b.dataset.id,r=profile(id);
    if(action==='connections-back')a.go('connections');
    if(action==='connection-new')openProfile();
    if(action==='connection-edit')openProfile(id);
    if(action==='connection-detail')a.go('connection',{id:id});
    if(action==='connection-draft-test'&&document.querySelector('#i-profile-form')){
      var target=document.querySelector('#i-profile-error');target.textContent='连接测试反馈示例：未执行真实测试；请核对网络、驱动和托管凭据。当前输入已保留。';return;
    }
    if(action==='connection-test'||action==='connection-draft-test'){
      ui.drawer('连接测试反馈（示例）','<div class="notice warn">未执行真实连接测试。以下仅展示反馈位置和处理方式。</div>'+a.kv([['连接',r?r.name:'当前表单示例'],['结果','示例：连接失败'],['耗时','示例 120 ms'],['数据库版本','未获取'],['驱动版本','未获取'],['处理建议','核对网络、驱动版本和托管凭据后重新测试']])+'<p class="small muted">结果不改变连接的“未验证”状态，也不代表数据库兼容性验证。</p>');
    }
    if(action==='connection-delete'&&!a.locked()&&r&&!r.managed){
      ui.drawer('删除连接配置','<p>确认删除“'+e(r.name)+'”？已绑定任务将无法继续运行。</p>'+a.notice,'<button data-close-drawer>取消</button><button class="primary" id="i-confirm-delete">删除本地示例</button>');
      document.querySelector('#i-confirm-delete').onclick=function(){if(a.locked())return;d.connections=d.connections.filter(function(c){return c!==r;});d.tasks.forEach(function(t){if(t.source===r.id){t.health='需关注';t.healthReason='示例连接已删除';}});ui.closeDrawer();a.go('connections');};
    }
    if(action==='catalog-detail'){
      var c=connector(id);ui.drawer(c.name+' · 配置要求',a.kv([['连接器 Key',c.id],['目录状态','示例启用'],['分类',c.category],['源类型',c.type],['默认引擎',c.engine],['排序',String(d.connectors.indexOf(c)+1)],['驱动状态',c.driver],['驱动策略',c.driver==='内置'?'内置驱动':'按目录要求准备'],['驱动主类',c.driverClass||'不适用'],['驱动文件','示例目录；待实际检查'],['更新时间','示例记录'],['说明','本地固定目录示例'],['必填字段',c.required],['可选字段','描述、归属部门、扩展配置'],['新建默认值','由选中连接器填充源类型'],['敏感字段','密码、认证凭据；不回显内容']]),'<button data-close-drawer>关闭</button>'+(c.driver==='缺失'?'<button disabled title="缺少必需驱动">创建数据源</button>':'<a class="button primary" href="connections.html?create=1&amp;connectorKey='+c.id+'">创建数据源</a>'),true);
    }
    if(action==='catalog-seed'&&!a.locked())document.querySelector('#i-catalog-feedback').textContent='同步内置示例已完成；当前仍为固定示例目录，未修改真实连接器。';
    if(action==='driver-upload'&&!a.locked())ui.drawer('上传 JDBC 驱动','<p class="notice warn">非密模块禁止上传涉密数据</p>'+a.notice+'<form id="i-driver-form">'+a.field('file','选择 JDBC 驱动 JAR','','file',{required:true,accept:'.jar'})+'<div id="i-driver-error" role="alert" class="field-error"></div></form>','<button data-close-drawer>取消</button><button class="primary" form="i-driver-form" type="submit">记录文件示例</button>');
    if(action==='driver-edit'&&!a.locked()){
      var driver=d.drivers.find(function(r){return r.id===id;});ui.drawer('编辑驱动信息',a.kv([['JAR 文件',driver.file],['路径',driver.path]])+'<form id="i-driver-form" data-id="'+e(id)+'"><div class="form-grid">'+a.field('driverClass','驱动主类',driver.driverClass)+a.field('version','版本号',driver.version)+a.field('jdk','JDK 版本',driver.jdk)+'</div></form>','<button data-close-drawer>取消</button><button class="primary" form="i-driver-form" type="submit">保存本地示例</button>');
    }
    if(action==='driver-detail'){var driver=d.drivers.find(function(r){return r.id===id;});ui.drawer('驱动详情',a.kv([['JAR 文件',driver.file],['驱动主类',driver.driverClass||'—'],['版本号',driver.version||'—'],['JDK',driver.jdk||'—'],['路径',driver.path],['状态',driver.status]]));}
    if(action==='driver-delete'&&!a.locked()){
      ui.drawer('确认删除','<p>删除本地驱动示例记录？真实驱动和容器均不改变。</p>','<button data-close-drawer>取消</button><button class="primary" id="i-confirm-delete">删除本地示例</button>');document.querySelector('#i-confirm-delete').onclick=function(){if(a.locked())return;d.drivers=d.drivers.filter(function(r){return r.id!==id;});ui.closeDrawer();driverRows();};
    }
    if(action==='file-parse'){
      if(document.querySelector('.i-file-parse'))return;

      var host=document.createElement('div');host.className='i-file-parse';host.innerHTML='<h3>Excel/CSV 字段解析</h3>'+a.field('parseFile','选择文件','','file',{required:true,accept:'.csv,.xls,.xlsx'})+a.field('sheet','工作表',['示例 Sheet1','示例 Sheet2'],'select')+a.field('header','表头行（1-based）','1','number')+a.field('start','数据起始行（1-based）','2','number')+a.field('delimiter','分隔符',',')+a.field('dateFormat','日期格式','yyyy-MM-dd HH:mm:ss')+a.field('merged','合并单元格填充',false,'checkbox')+a.field('skipErrors','容错跳过',true,'checkbox')+'<p class="small muted">字段解析只展示固定示例，不读取或上传实际内容。</p>';document.querySelector('#i-parse-state').textContent='请在下方选择文件；仅展示选择结果';document.querySelector('#i-profile-specific').appendChild(host);
    }
  });
}());
