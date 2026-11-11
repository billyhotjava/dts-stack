(function(){
  'use strict';var M=window.DTS_M;if(!M)return;var d=M.data,ui=window.DTS_UI,e=M.e;
  M.standardKind=function(){return M.view.slice(10);};
  M.standards=function(){
    var kind=M.standardKind(),title=M.meta().title,rows=M.filtered(kind==='mappings'?window.DTS_MODEL_FLOW.bindingRows():d.standards[kind]);
    var headers={fields:['数据元名称','标准字段名','标准类型','长度限制','格式规则','脱敏等级','操作'],codes:['代码集编码','名称','值数量','数据域','适用范围','版本','状态','操作'],roots:['词根编码','中文词根','英文全称','英文缩写','分类','版本','状态','操作'],dictionary:['词条编码','中文名称','业务定义','别名','分类','版本','状态','操作'],mappings:['字段编码','名称','标准或码表','所属模型','数据类型','版本','状态','引用检查','操作']};
    var actions=(kind==='mappings'?M.btn('智能补全标准','mapping-suggest','',false,true):'')+(kind!=='fields'?M.btn('导入标准包','standard-import','',false,true):'')+M.btn(kind==='fields'?'新增数据元':'新建'+title,'standard-create','',false,true);
    var body=M.search(kind==='fields'?'搜索数据元':'搜索编码、名称、定义或数据域')+M.table(headers[kind],M.pages(rows).map(function(r){
      var cells;
      if(kind==='fields')cells=[e(r.name),e(r.code),e(r.dataType),e(r.length),'<span class="m-long">'+e(r.definition)+'</span>',e(r.security)];
      if(kind==='codes')cells=[e(r.code),e(r.name),e(r.count),e(r.domain),e(r.scope),'v'+r.version,e(r.state)];
      if(kind==='roots')cells=[e(r.code),e(r.name),e(r.definition),e(r.scope),e(r.domain),'v'+r.version,e(r.state)];
      if(kind==='dictionary')cells=[e(r.code),e(r.name),'<span class="m-long">'+e(r.definition)+'</span>',e(r.scope),e(r.domain),'v'+r.version,e(r.state)];
      if(kind==='mappings')cells=[e(r.code),e(r.name),e(r.standard),e(r.model),e(r.dataType),'v'+r.version,e(r.state),e(r.status)];
      cells.push((kind==='fields'?M.btn('详情','standard-detail',r.id):'')+M.btn('编辑','standard-edit',r.id,kind==='mappings'&&r.state!=='草稿',true)+(kind==='codes'?M.btn('归档','standard-archive',r.id,r.state==='已废弃',true):'')+(kind==='fields'?M.btn('删除','standard-delete',r.id,false,true):''));return cells;
    }))+M.pager(rows.length);
    if(kind==='dictionary')body='<p class="notice">命名词典的归档入口尚未开放，保留已有记录。</p>'+body;
    if(kind==='mappings')body='<p class="notice">只有草稿模型可以维护映射；已发布模型的映射只读。</p>'+body;
    if(kind==='fields')body=M.panel('标准包批量维护','<p>统一向导提供业务术语、数据元、码表和计量单位的预检、应用及整包回滚。</p>'+M.btn('下载标准包模板（评审示例）','standard-package-template','',false,true)+M.btn('导入标准包','standard-package-native','',false,true)+'')+body;
    var supplement=kind==='fields'?M.panel('制度文件（本轮新增内容提案）','<p>沿用标准目录补充制度文件送审、版本比较与下载。文件内容及审批规则待共同评审。</p><details><summary class="button">展开制度文件评审区</summary>'+M.embed('standards.html?pg=PG-002','制度文件送审、版本与下载补充')+'</details>'):'';
    M.setPage(kind==='fields'?'数据治理中心 · 标准管理 / 数据元':title,actions,M.panel(title,body)+supplement+M.note);
  };
  M.standardEditor=function(id){
    var kind=M.standardKind();if(kind==='mappings')return M.mappingEditor(id);var r=id?d.standards[kind].find(function(x){return x.id===id;}):null,f=M.field,body='';
    if(kind==='mappings'){
      var models=d.models.filter(function(x){return x.state==='草稿'||x.id===(r&&r.modelId);});
      body=f('modelId','所属模型',[['','请选择模型']].concat(models.map(function(x){return [x.id,x.name+'（'+x.state+'）'];})),'select',{required:true,disabled:!!r,value:r&&r.modelId})+
      f('code','模型字段',[['','请选择字段'],['record_id','付款流水号（record_id，BIGINT）'],['amount','实际付款金额（amount，DECIMAL）']],'select',{required:true,disabled:!!r,value:r&&r.code})+
      f('standard','数据元标准',[['','请选择标准']].concat(d.standards.fields.map(function(x){return [x.name,x.name+'（'+x.code+'，v'+x.version+'）'];})),'select',{required:true,value:r&&r.standard,wide:true});
    }else if(kind==='fields'){
      [['name','数据元名称',true],['code','标准字段名',true],['dataType','数据类型',true],['domain','所属数据域',true],['description','业务定义',true],['source','来源系统',true],['length','长度限制'],['precision','精度'],['scale','小数位数'],['defaultValue','默认值']].forEach(function(x){body+=f(x[0],x[1],r?(x[0]==='description'?r.definition:r[x[0]]):'',x[0]==='description'?'textarea':x[0]==='length'||x[0]==='precision'||x[0]==='scale'?'number':'text',{required:!!x[2],wide:x[0]==='description'});});
      body+=f('security','密级',['公开','内部','秘密','机密'],'select',{value:r?r.security:'内部'})+f('codeSet','代码集',[['','不绑定'],['DEMO_STATUS','示例状态代码集']],'select',{value:r&&r.codeSet})+f('nullable','允许为空',r?r.nullable:true,'checkbox')+f('isPk','主键',r&&r.isPk,'checkbox');
    }else{
      var root=kind==='roots';
      body=f('code',root?'词根编码':'编码',r?r.code:'','text',{required:true,disabled:!!r})+f('name',root?'中文词根':'名称',r?r.name:'','text',{required:true});
      if(!root)body+=f('dataType','数据类型',['','STRING','BOOLEAN','INT','BIGINT','DECIMAL','DATE','TIMESTAMP'],'select',{value:r&&r.dataType});
      body+=f('domain',root?'分类':'数据域',kind==='codes'?['','项目资金域']:r?r.domain:'',kind==='codes'?'select':'text',{value:r&&r.domain})+f('scope',root?'英文缩写':'适用范围',r?r.scope:'','text',{required:root})+f('version','版本',r?r.version:1,'number');
      body+=f('definition',root?'英文全称':'业务定义',r?r.definition:'',root?'text':'textarea',{required:root,wide:!root});
      if(kind==='codes')body+=f('state','状态',['草稿','已发布','已废弃'],'select',{value:r?r.state:'草稿'});
    }
    M.dialog((r?'编辑':'新建')+(kind==='fields'?'数据元':M.meta().title),body,function(values){
      if(kind==='mappings'){
        var model=d.models.find(function(x){return x.id===(r?r.modelId:values.modelId);}),field=(model&&model.fields||[]).find(function(x){return x.name===(r?r.code:values.code);});
        if(!model||model.state!=='草稿')return M.error('请选择可编辑的草稿模型');
        if(!field)return M.error('所选字段不属于当前模型，请重新选择');
        values.modelId=model.id;values.model=model.name;values.code=field.name;values.name=field.label;values.dataType=field.type;values.state='草稿';
      }
      var code=r&&kind!=='fields'?r.code:values.code;
      if(d.standards[kind].some(function(x){return x!==r&&x.code===code&&(kind!=='mappings'||x.modelId===values.modelId);}))return M.error('编码已经存在，请使用唯一编码');
      if(kind==='fields'){values.definition=values.description;delete values.description;if(Number(values.scale)>Number(values.precision)&&values.precision)return M.error('小数位数不能大于精度');}
      var target=r||{id:'standard-'+Date.now(),version:1,state:'有效',references:0,count:0};Object.assign(target,values);target.code=code;target.version=Number(values.version||target.version);if(!r)d.standards[kind].unshift(target);
      ui.closeDrawer();M.render();ui.toast('标准定义已在本页更新（示例）');
    });
    if(kind==='mappings'&&!r){var modelSelect=document.querySelector('#m-modelId');modelSelect.addEventListener('change',function(){var model=d.models.find(function(x){return x.id===modelSelect.value;});document.querySelector('#m-code').innerHTML='<option value="">请选择字段</option>'+((model&&model.fields)||[]).map(function(x){return '<option value="'+e(x.name)+'">'+e(x.label)+'（'+e(x.name)+'）</option>';}).join('');});}
  };
  M.actions['standard-package-native']=function(){var q=new URLSearchParams(location.search);q.set('view','standard-package');q.set('from','elements');location.href='governance-native.html?'+q.toString();};
  M.actions['standard-package-template']=function(){var link=document.createElement('a');link.href='assets/standard-package-review-template.zip';link.download='standard-package-review-template.zip';link.click();};
  M.actions['standard-create']=function(){M.standardEditor();};M.actions['standard-edit']=M.standardEditor;
  M.actions['standard-detail']=function(id){var r=d.standards.fields.find(function(x){return x.id===id;}),references=window.DTS_MODEL_FLOW.references(id);ui.drawer('数据元详情与引用',M.kv([['名称',r.name],['标准字段名',r.code],['数据类型',r.dataType],['业务定义',r.definition],['来源系统',r.source],['数据域',r.domain],['密级',r.security],['引用数量',references.length]])+M.panel('引用关系',references.length?M.table(['类型','名称','原因'],references.map(function(row){return ['模型字段',e(row.model+'.'+row.code),e('引用 v'+row.version+' · '+row.status)];})):'<p>暂无引用（示例）</p>')+M.note);};
  M.actions['standard-delete']=function(id){var r=d.standards.fields.find(function(x){return x.id===id;});if(window.DTS_MODEL_FLOW.references(id).length)return ui.drawer('数据元仍被引用','<p>删除被阻止：当前数据元被项目付款明细字段引用。请先解除引用。</p>'+M.note);if(!window.confirm('确认删除无引用的数据元“'+r.name+'”？'))return;d.standards.fields=d.standards.fields.filter(function(x){return x.id!==id;});M.render();ui.toast('已删除本地示例数据元');};
  M.actions['standard-archive']=function(id){var r=d.standards.codes.find(function(x){return x.id===id;});if(window.confirm('确认将代码集标记为已废弃？')){r.state='已废弃';M.render();}};
  M.actions['mapping-suggest']=function(){
    var candidates=[];d.models.filter(function(model){return model.state==='草稿';}).forEach(function(model){model.fields.forEach(function(field){var standard=d.standards.fields.find(function(row){return row.code===field.name&&!window.DTS_MODEL_FLOW.typeIssue(field,row);});if(standard&&window.DTS_MODEL_FLOW.bindingStatus(field)!=='CURRENT')candidates.push([e(model.name),e(field.name),e(standard.name+' v'+standard.version),'待核对',M.btn('应用候选','mapping-apply',model.id+'|'+field.name,false,true)]);});});
    ui.drawer('智能补全标准 · 固定候选示例','<p>只按本地字段编码与类型生成候选，供人工核对；不调用外部 AI 或后台服务。</p>'+M.table(['模型','字段','候选标准','状态','操作'],candidates)+M.note);M.lock();
  };
  M.actions['mapping-apply']=function(value){var parts=value.split('|'),model=d.models.find(function(row){return row.id===parts[0];}),field=model&&model.fields.find(function(row){return row.name===parts[1];}),standard=field&&d.standards.fields.find(function(row){return row.code===field.name;});if(!model||model.state!=='草稿'||!field||!standard)return M.error('候选已经失效，请重新生成。');var issue=window.DTS_MODEL_FLOW.bindField(field,standard.id+'@'+standard.version);if(issue)return M.error(issue);delete M.modelDrafts[model.id];window.DTS_SESSION.save();ui.closeDrawer();M.render();ui.toast('已应用到当前评审会话；未修改业务后台');};
  M.actions['standard-import']=function(){if(M.standardKind()==='mappings')return M.actions['standard-package-native']();
    M.importFile='';M.importPreview=false;
    ui.drawer('导入标准包','<div class="m-view"><p>选择文件后载入固定预检示例；本稿不解析文件，安全检查与应用结果留待后台实现验证。</p>'+M.field('package','选择标准包','','file',{required:true,accept:'.zip,.json'})+'<div id="m-import-report"></div><p id="m-error" role="alert" class="m-error"></p></div>','<button data-close-drawer>取消</button>'+M.btn('载入预检示例','standard-preview','',false,true)+M.btn('应用示例','standard-apply','',true,true),true);M.lock();
    document.querySelector('#m-package').addEventListener('change',function(){M.importFile=this.files.length?this.files[0].name:'';M.importPreview=false;document.querySelector('#m-import-report').innerHTML='';var apply=document.querySelector('[data-m-action="standard-apply"]');apply.disabled=true;apply.dataset.mFixed='true';M.lock();});
  };
  M.actions['standard-preview']=function(){if(!/\.(zip|json)$/i.test(M.importFile))return M.error('请选择 ZIP 或 JSON 标准包；本稿只读取文件名');M.importPreview=true;document.querySelector('#m-import-report').innerHTML=M.panel('固定预检结果（未解析所选文件）',M.kv([['所选文件',M.importFile],['示例新增记录',1],['示例冲突',0],['真实文件检查','未执行']])+M.note);var apply=document.querySelector('[data-m-action="standard-apply"]');apply.disabled=false;delete apply.dataset.mFixed;M.lock();M.error('');};
  M.actions['standard-apply']=function(){if(!M.importPreview)return;var kind=M.standardKind();if(kind==='mappings')return M.actions['standard-package-native']();var template=JSON.parse(JSON.stringify(d.standards[kind][0]));template.id='import-'+Date.now();template.code='DEMO_IMPORT_'+Date.now();template.name='示例导入标准';if(kind==='mappings'){template.modelId='model-draft';template.model='项目付款明细';template.state='草稿';}d.standards[kind].unshift(template);d.importHistory.push({file:M.importFile,type:'标准包',result:'本地示例应用，未解析文件'});ui.closeDrawer();M.render();ui.toast('固定示例已应用；未导入所选文件');};
}());
