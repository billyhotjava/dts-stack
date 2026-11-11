(function(){
  'use strict';var M=window.DTS_M;if(!M)return;var d=M.data,ui=window.DTS_UI,e=M.e;
  M.modelDrafts={};M.batch=[];M.department='项目管理部';
  M.modelPermission=function(){return !ui.isLocked()&&!M.historical&&M.model&&M.model.state!=='已归档';};
  M.syncDirty=function(){M.dirty=Object.values(M.modelDrafts).some(function(x){return x.dirty;})||Boolean(M.metricDirty);};
  M.openModel=function(id){
    if(!M.modelDrafts[id]){var original=d.models.find(function(x){return x.id===id;});if(!original)return;M.modelDrafts[id]={value:JSON.parse(JSON.stringify(original)),dirty:false};}
    if(M.tabs.indexOf(id)<0)M.tabs.push(id);M.active=id;M.model=M.modelDrafts[id].value;M.historical=false;M.step='design';M.transformPreview=null;if(M.model.operatorState)M.operatorStates[id]=M.model.operatorState;M.workbench();
  };
  M.workbench=function(){
    var tabs='<div class="m-tabs" role="tablist">'+M.btn('模型列表','model-directory')+M.tabs.map(function(id){var record=M.modelDrafts[id];return '<span>'+M.btn(record.value.name+(record.dirty?' *':''),'model-tab',id)+M.btn('×','model-close',id)+'</span>';}).join('')+'</div>';
    var directory='<aside class="m-directory" aria-label="模型对象目录"><h3>对象目录</h3><input data-search id="m-object-search" aria-label="搜索模型对象" placeholder="搜索模型对象"><select data-filter id="m-object-type" aria-label="目录对象类型"><option value="">全部对象类型</option>'+['维度','贴源表','维度表','明细表','汇总表','应用表'].map(function(t){return '<option>'+t+'</option>';}).join('')+'</select><div id="m-object-list">'+M.objectButtons('','')+'</div></aside>';
    var context='<div class="m-toolbar m-page-controls"><label for="m-department">所属部门</label><select id="m-department" data-filter><option'+(M.department==='项目管理部'?' selected':'')+'>项目管理部</option><option'+(M.department==='示例第二部门'?' selected':'')+'>示例第二部门</option></select><button disabled title="跨部门引用与共享审批尚未开放">跨部门共享审批</button><span class="muted small">部门切换只展示本地范围示例，不代表真实授权。</span></div>';
    M.setPage('维度建模','',context+tabs+'<div class="m-columns">'+directory+'<div>'+((M.model&&M.active!=='directory')?M.modelEditor():M.modelCatalog())+'</div></div>'+M.note);
    if(M.model)M.lock();
  };
  M.objectButtons=function(query,type){return d.models.filter(function(x){return (x.department===M.department)&&(!query||[x.code,x.name].join(' ').indexOf(query)>=0)&&(!type||type===x.type);}).map(function(x){return '<button type="button" class="'+(M.active===x.id?'active':'')+'" data-m-action="model-open" data-id="'+x.id+'">'+e(x.name)+'<br><small>'+e(x.code)+'</small></button>';}).join('')||'<p>没有匹配对象</p>';};
  M.modelCatalog=function(){
    var rows=M.filtered(d.models.filter(function(x){return x.department===M.department;}));
    var actions='<div class="m-toolbar">'+M.btn('刷新','refresh')+M.btn('新建模型','model-create','',false,true)+M.btn('逆向导入','goto','dimensions-reverse',false,true)+M.btn('批量构建','model-build-batch','',M.batch.length===0,true)+M.btn('发布版本','model-release-batch','',M.batch.length===0,true)+'</div>';
    return M.panel('模型列表',actions+M.search('搜索模型名称或编码',[['domain','数据域',['项目资金域']],['type','对象类型',['贴源表','维度','维度表','明细表','汇总表','应用表']],['layer','数仓分层',['ODS_RAW','ODS_STANDARDIZED','STG','DWD','DWS','ADS']],['state','状态',['草稿','已发布','已归档']]])+M.table(['选择','名称','编码','类型','数据域','分层','状态','修订','构建状态','已发布版本','操作'],M.pages(rows).map(function(r){return ['<input type="checkbox" data-m-batch="'+r.id+'" aria-label="选择'+e(r.name)+'"'+(M.batch.indexOf(r.id)>=0?' checked':'')+(r.type==='维度'||r.state==='已归档'?' disabled':'')+'>',M.btn(r.name,'model-open',r.id),e(r.code),e(r.type),e(r.domain),e(r.layer),e(r.state),'r'+r.revision,e(r.build),e(r.release),M.btn('打开','model-open',r.id)+M.btn('关系','model-relations',r.id)+M.btn('版本记录','model-versions',r.id)+M.btn('归档','model-archive',r.id,r.state==='已归档',true)+M.btn('删除','model-remove',r.id,r.state!=='草稿',true)];}))+M.pager(rows.length));
  };
  M.modelEditor=function(){
    var r=M.model,readonly=!M.modelPermission(),f=M.field;
    var steps=r.type==='维度'?'': '<div class="m-steps">'+[['design','模型设计'],['implementation','加工配置'],['build','构建']].map(function(x){return '<button type="button" class="'+(M.step===x[0]?'primary':'')+'" data-m-action="model-step" data-id="'+x[0]+'"'+(M.historical&&x[0]!=='design'?' disabled':'')+'>'+x[1]+'</button>';}).join('')+'</div>';
    var toolbar='<div class="m-toolbar">'+M.btn('返回模型列表','model-directory')+M.btn('保存','model-save','',readonly,true)+M.btn('版本记录','model-versions',r.id)+M.btn('查看关联','model-relations',r.id)+(r.type==='应用表'?M.btn('编辑共享','model-sharing',r.id,readonly,true):'')+(M.historical?M.btn('打开当前设计','model-current',r.id):'')+'</div>';
    var heading='<h2>'+e(r.name)+' <span class="m-pill">'+e(r.state)+' · r'+r.revision+'</span></h2>';
    var body;
    if(M.step==='design'){
      body='<form id="m-model-form" data-m-model-form><fieldset'+(readonly?' disabled':'')+'><div class="m-form">'+f('name','模型名称',r.name,'text',{required:true})+f('code','模型编码',r.code,'text',{required:true,disabled:r.saved})+f('type','模型类型',[r.type],'select',{value:r.type,disabled:true})+f('category','业务分类',['项目与财务管理'],'select',{value:r.category})+f('domain','数据域',['项目资金域'],'select',{value:r.domain})+(r.type==='维度'?'':f('layer','数仓分层',[r.layer],'select',{value:r.layer,disabled:true}))+f('description','业务说明',r.description,'textarea',{required:true,wide:true})+'</div><h3>'+(r.type==='维度'?'维度属性':'字段设计')+'</h3>'+'</fieldset>'+M.fieldEditor(r,readonly)+'</form>'+(r.type==='维度'?M.panel('维度成员',M.table(['编码','名称','状态'],[['DEMO_01','项目编码成员','草稿']])+M.btn('维护成员','dimension-record','',readonly,true)):'');
    }else if(M.step==='implementation'){
      body='<div class="m-tabs">'+M.btn('可视化加工','model-mode','visual')+M.btn('代码模式','model-mode','code')+'</div>'+(M.codeMode?'<p>代码模式查看固定 SQL 示例，未执行解析或加工。</p><pre class="m-code">'+e('select record_id, project_code, contract_code, record_date, amount, currency\nfrom public.ods_project_payment')+'</pre>':M.visualTransform()+M.panel('算子补充提案','<p>输入、转换、过滤、关联、聚合和去重沿用上方现有表单；画布同时保留其他算子的补充提案。</p>'+M.embed('model-editor.html?pg=PG-017','模型加工配置算子补充')));
    }else{
      body=M.kv([['当前设计修订','r'+r.revision],['阶段检查',M.modelDrafts[r.id]&&M.modelDrafts[r.id].dirty?'有未保存修改，需先保存':'尚未完成真实检查'],['构建状态',r.build],['发布版本',r.release]])+'<div class="m-toolbar">'+M.btn('检查示例','model-check',r.id,readonly,true)+M.btn('构建模型','model-build',r.id,readonly||!r.saved||M.modelDrafts[r.id].dirty,true)+M.btn('发布版本','model-release',r.id,readonly||!r.saved||M.modelDrafts[r.id].dirty,true)+'</div><p>构建与发布是两个独立操作。本稿仅展示确认、等待与失败反馈，不生成实物表或发布版本。</p>';
    }
    return '<section class="m-stage">'+heading+(M.historical?'<p role="status">当前为历史设计修订，只读查看；构建与发布结果从版本记录查看。</p>':'')+toolbar+steps+body+'<p id="m-error" role="alert" class="m-error"></p></section>';
  };
  M.saveModel=function(){
    if(!M.modelPermission())return false;var r=M.model;
    if(!r.name.trim()||!r.code.trim()||!r.description.trim())return M.error('请填写模型名称、编码和业务说明'),false;
    if(!/^[A-Za-z_][A-Za-z0-9_]*$/.test(r.code))return M.error('模型编码请使用字母、数字和下划线，且以字母或下划线开头'),false;
    if(!r.fields.length)return M.error('至少保留一个字段'),false;
    var names=r.fields.map(function(x){return x.name;});if(names.some(function(n){return !/^[A-Za-z_][A-Za-z0-9_]*$/.test(n);})||new Set(names).size!==names.length)return M.error('字段名必须有效且不能重复'),false;
    r.saved=true;r.revision+=1;if(M.operatorStates[r.id])r.operatorState=M.operatorStates[r.id];var index=d.models.findIndex(function(x){return x.id===r.id;});if(index>=0)d.models[index]=JSON.parse(JSON.stringify(r));else d.models.unshift(JSON.parse(JSON.stringify(r)));
    M.modelDrafts[r.id].dirty=false;M.syncDirty();M.workbench();var persisted=window.DTS_SESSION.save();ui.toast(persisted?'模型定义已保存到当前评审会话（示例）':'模型定义已更新到本页；跨页保存不可用（示例）');return true;
  };
  M.markModelDirty=function(){M.modelDrafts[M.model.id].dirty=true;M.syncDirty();};
  M.actions['model-open']=M.openModel;M.actions['model-tab']=function(id){M.active=id;M.model=M.modelDrafts[id].value;M.historical=false;M.workbench();};
  M.actions['model-directory']=function(){M.active='directory';M.model=null;M.historical=false;M.workbench();};
  M.actions['model-close']=function(id){if(M.modelDrafts[id].dirty&&!window.confirm('该模型有未保存内容，确认放弃修改并关闭？'))return;delete M.modelDrafts[id];M.tabs=M.tabs.filter(function(x){return x!==id;});M.active='directory';M.model=null;M.syncDirty();M.workbench();};
  M.actions['model-save']=M.saveModel;
  M.actions['model-create']=function(){
    M.dialog('新建模型',M.field('kind','模型类型',['贴源表','维度','维度表','明细表','汇总表','应用表'],'select',{value:'明细表',required:true})+M.field('category','业务分类',['项目与财务管理'],'select',{required:true})+M.field('name','模型名称','','text',{required:true})+M.field('code','模型编码','','text',{required:true}),function(v){if(!/^[A-Za-z_][A-Za-z0-9_]*$/.test(v.code))return M.error('模型编码请使用字母、数字和下划线，且以字母或下划线开头');if(d.models.some(function(x){return x.code===v.code;}))return M.error('该模型编码已经存在');var id='model-'+Date.now(),r={id:id,code:v.code,name:v.name,type:v.kind,layer:({'贴源表':'ODS_RAW','维度':'—','维度表':'DWD','明细表':'DWD','汇总表':'DWS','应用表':'ADS'})[v.kind],domain:'项目资金域',category:v.category,department:M.department,state:'草稿',revision:0,description:'',fields:[],build:'尚未构建',release:'尚未发布',saved:false};M.modelDrafts[id]={value:r,dirty:true};M.tabs.push(id);M.active=id;M.model=r;M.step='design';M.syncDirty();ui.closeDrawer();M.workbench();});
  };
  M.actions['model-field-add']=function(){if(!M.modelPermission())return;var input=document.getElementById('m-insert-count'),count=Number(input?input.value:1);if(!Number.isInteger(count)||count<1||count>20)return M.error('插入行数应为1～20的整数。');for(var i=0;i<count;i++)M.model.fields.push({name:'',label:'',type:'STRING',role:'ATTRIBUTE',pk:false,nullable:true,standard:'—',securityLevel:'INTERNAL',length:'',precision:'',scale:''});M.markModelDirty();M.workbench();};
  M.actions['model-field-remove']=function(id){if(!M.modelPermission())return;M.model.fields.splice(Number(id),1);M.markModelDirty();M.workbench();};
  M.actions['model-field-import']=function(){ui.drawer('从 Excel 识别字段 · 固定预览','<p>正式流程需要解析 Excel 并检查字段上限、重复字段和类型。本稿提供固定字段预览，不读取所选文件。</p>'+M.table(['字段名','中文名','类型','冲突'],[['new_demo_field','示例新字段','STRING',M.model.fields.some(function(x){return x.name==='new_demo_field';})?'重复，应用时跳过':'无']])+M.note,'<button data-close-drawer>取消</button>'+M.btn('应用固定示例','model-fields-apply','',false,true),true);M.lock();};
  M.actions['model-fields-apply']=function(){if(!M.modelPermission())return;if(!M.model.fields.some(function(x){return x.name==='new_demo_field';}))M.model.fields.push({name:'new_demo_field',label:'示例新字段',type:'STRING',pk:false,nullable:true,standard:'—'});M.markModelDirty();ui.closeDrawer();M.workbench();};
  M.actions['model-step']=function(step){if(M.historical&&step!=='design')return;M.step=step;M.codeMode=false;M.workbench();};M.actions['model-mode']=function(mode){M.codeMode=mode==='code';M.workbench();};
  M.actions['model-relations']=function(id){M.graph.selected=id;M.graph.focus=id;M.go('graphs-models');};
  M.actions['model-check']=function(){var F=window.DTS_MODEL_FLOW;ui.drawer('阶段检查 · 静态预览',M.table(['检查项','示例状态'],[['模型基本信息',M.modelDrafts[M.model.id].dirty?'有未保存修改':M.model.saved?'已保存（本地）':'未保存'],['加工编译与依赖','未执行后台检查'],['目标表和权限','未执行后台检查']])+M.panel('字段标准引用',M.table(['字段','引用版本','当前版本','静态检查结果'],M.model.fields.map(function(field){var standard=F.standard(field);return [e(field.name),field.standardElementVersion?'v'+field.standardElementVersion:'未关联',standard?'v'+standard.version:'—',e(F.bindingStatus(field))];})))+M.note);};
  M.deliveryDialog=function(kind,ids){
    var models=ids.map(function(id){return d.models.find(function(x){return x.id===id;});}).filter(Boolean),title=kind==='build'?'构建模型':'发布版本';
    ui.drawer(title+' · 确认示例',M.table(['模型','固定修订','操作前检查'],models.map(function(r){return [e(r.name),'r'+r.revision,kind==='build'?'待编译、依赖、权限检查':'待核对已构建结果'];}))+'<p>此操作不触发真实构建或发布。继续后显示等待示例，可切换失败状态检查反馈。</p>'+M.note,'<button data-close-drawer>取消</button>'+M.btn('查看等待示例','delivery-wait',kind,false,true),true);M.lock();
  };
  M.actions['model-build']=function(id){M.deliveryDialog('build',[id]);};M.actions['model-release']=function(id){M.deliveryDialog('release',[id]);};M.actions['model-build-batch']=function(){M.deliveryDialog('build',M.batch);};M.actions['model-release-batch']=function(){M.deliveryDialog('release',M.batch);};
  M.actions['delivery-wait']=function(kind){ui.drawer((kind==='build'?'构建':'发布')+' · 等待示例','<p role="status">已进入等待状态（示例），未提交后台任务。当前设计修订和已发布版本均未变化。</p>'+M.note,'<button data-close-drawer>关闭</button>'+M.btn('查看失败反馈','delivery-failure',kind),true);};
  M.actions['delivery-failure']=function(kind){ui.drawer((kind==='build'?'构建':'发布')+'失败 · 示例','<p role="alert">示例原因：目标连接不可用。保留原模型和原发布版本，等待处理连接问题后再次提交。</p><p>当前示例未访问任何连接，也未实际重试。</p>'+M.note);};
  M.actions['model-versions']=function(id){var r=d.models.find(function(x){return x.id===id;})||M.model;ui.drawer('模型版本记录',M.table(['设计修订','状态','构建','发布','操作'],[['r'+r.revision,e(r.state),e(r.build),e(r.release),M.btn('打开当前设计','model-current',id)],['r'+Math.max(0,r.revision-1),'历史设计示例','未提供真实证据','未提供真实证据',M.btn('只读查看','model-history',id)]])+M.note);};
  M.actions['model-current']=function(id){ui.closeDrawer();delete M.modelDrafts[id];M.openModel(id);};
  M.actions['model-history']=function(id){ui.closeDrawer();M.openModel(id);M.historical=true;M.model=JSON.parse(JSON.stringify(M.model));M.model.revision=Math.max(0,M.model.revision-1);M.workbench();};
  M.actions['model-archive']=function(id){if(!window.confirm('归档后模型只读，确认归档此本地示例？'))return;var r=d.models.find(function(x){return x.id===id;});r.state='已归档';delete M.modelDrafts[id];M.tabs=M.tabs.filter(function(x){return x!==id;});M.active='directory';M.model=null;M.syncDirty();M.workbench();};
  M.actions['model-remove']=function(id){var r=d.models.find(function(x){return x.id===id;});if(r.state!=='草稿')return;if(window.DTS_MODEL_FLOW.bindingRows().some(function(x){return x.modelId===id;}))return ui.drawer('模型存在引用','<p>示例模型存在标准映射引用，删除被阻止。请先处理引用关系。</p>');if(!window.confirm('确认删除本地草稿？'))return;d.models=d.models.filter(function(x){return x.id!==id;});delete M.modelDrafts[id];M.tabs=M.tabs.filter(function(x){return x!==id;});M.syncDirty();M.workbench();};
  M.actions['model-sharing']=function(){M.dialog('编辑共享',M.field('scope','共享范围',['本部门','指定用户'],'select',{value:'本部门'})+M.field('users','指定用户','示例协作者')+M.field('permission','权限',['只读','编辑'],'select',{value:'只读'}),function(){ui.closeDrawer();ui.toast('已保存本地共享范围示例；未授予实际权限');});};
  M.actions['dimension-record']=function(){M.dialog('维度成员',M.field('code','成员编码','DEMO_01','text',{required:true})+M.field('name','成员名称','项目编码成员','text',{required:true}),function(v){if(!/^[A-Za-z0-9_]+$/.test(v.code))return M.error('成员编码请使用稳定的字母、数字或下划线');ui.closeDrawer();ui.toast('维度成员已更新（本地示例）');});};
  document.addEventListener('input',function(event){var el=event.target;if(el.id==='m-object-search'){document.querySelector('#m-object-list').innerHTML=M.objectButtons(el.value,document.querySelector('#m-object-type').value);return;}if(el.closest('[data-m-model-form]')&&M.modelPermission()){
      if(el.hasAttribute('data-m-column')||el.id==='m-insert-count')return;
      if(el.dataset.mField){var field=M.model.fields[Number(el.dataset.index)],key=el.dataset.mField;if(key==='standard'){var issue=window.DTS_MODEL_FLOW.bindField(field,el.value);if(issue){el.value=window.DTS_MODEL_FLOW.bindingValue(field);return M.error(issue);}M.markModelDirty();M.workbench();return;}if(key==='nonNull')field.nullable=!el.checked;else field[key]=el.type==='checkbox'?el.checked:el.value;if(key==='pk'&&el.checked){field.role='KEY';field.nullable=false;}if(key==='role'){field.pk=el.value==='KEY';if(field.pk)field.nullable=false;}if(key==='type'&&el.value==='DECIMAL'){if(!field.precision)field.precision='18';if(field.scale==null||field.scale==='')field.scale='2';}if(key==='type'||key==='role'||key==='pk'){M.markModelDirty();M.workbench();return;}}else if(el.name)M.model[el.name]=el.value;M.markModelDirty();
    }});
  document.addEventListener('change',function(event){var el=event.target;
    if(el.id==='m-object-type')document.querySelector('#m-object-list').innerHTML=M.objectButtons(document.querySelector('#m-object-search').value,el.value);
    if(el.id==='m-department'){if(!M.confirmLeave()){el.value=M.department;return;}M.department=el.value;M.tabs=[];M.modelDrafts={};M.model=null;M.active='directory';M.dirty=false;M.workbench();}
    if(el.hasAttribute('data-m-batch')){if(el.checked)M.batch.push(el.dataset.mBatch);else M.batch=M.batch.filter(function(x){return x!==el.dataset.mBatch;});document.querySelectorAll('[data-m-action="model-build-batch"],[data-m-action="model-release-batch"]').forEach(function(button){button.disabled=ui.isLocked()||!M.batch.length;button.dataset.mFixed=String(!M.batch.length);if(M.batch.length)delete button.dataset.mFixed;});M.lock();}
  });
}());
