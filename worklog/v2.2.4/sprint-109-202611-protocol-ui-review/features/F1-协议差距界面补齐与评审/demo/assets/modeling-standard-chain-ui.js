(function () {
 'use strict';var M=window.DTS_M;if(!M)return;function bound(value){return value==null||value===''?'未设置':value;}var C=window.DTS_STANDARD_CHAIN,d=M.data,e=M.e,ui=window.DTS_UI;
 M.basisSelector=function(record){
  var refs=record&&record.basisDocuments||[];
  return '<label class="wide">依据文件<select id="m-basis-documents" name="basisDocumentsSelection" multiple size="3" data-m-mutate>'+d.standardDocuments.filter(function(doc){return doc.version&&doc.state==='已发布';}).map(function(doc){var current=refs.find(function(ref){return ref.id===doc.id;}),html='';if(current&&current.version!==doc.version)html+='<option selected value="'+e(doc.id+'@'+current.version)+'">'+e(doc.name+' · 已引用 v'+current.version+'（当前 v'+doc.version+'）')+'</option>';return html+'<option value="'+e(doc.id+'@'+doc.version)+'"'+(current&&current.version===doc.version?' selected':'')+'>'+e(doc.name+' · v'+doc.version)+'</option>';}).join('')+'</select><small>可选择多份文件；未选择时保留为无依据文件的技术标准。</small></label>';
 };
 M.selectedBasis=function(){return Array.from(document.getElementById('m-basis-documents').selectedOptions).map(function(option){var parts=option.value.split('@');return {id:parts[0],version:Number(parts[1])};});};
 M.elementDetail=function(id){
  var r=d.standards.fields.find(function(row){return row.id===id;});if(!r)return;
  var references=window.DTS_MODEL_FLOW.references(id),rules=C.impact(id).rules,code=d.standards.codes.find(function(row){return row.code===r.codeSet;});
  ui.drawer('数据元详情与引用',M.kv([['名称',r.name],['标准字段名',r.code],['数据类型',r.dataType],['业务定义',r.definition],['来源系统',r.source],['数据域',r.domain],['密级',r.security],['当前版本','v'+r.version],['最小值',r.minimum==null||r.minimum===''?'未设置':r.minimum],['最大值',r.maximum==null||r.maximum===''?'未设置':r.maximum],['依据文件',C.basisLabel(r)],['代码集',code?code.name+' · '+code.code+' · v'+code.version:'未绑定'],['模型字段引用',references.length],['关联有效质量规则',rules.length]])+M.panel('模型字段与标准映射',references.length?M.table(['名称','字段','引用版本','状态'],references.map(function(row){return [e(row.model),e(row.code),'v'+row.version,e(row.status)];})):'<p>暂无引用。</p>')+M.panel('关联质量规则',rules.length?M.table(['名称','规则版本','标准版本','状态'],rules.map(function(rule){return [e(rule.name),'v'+rule.version,'v'+rule.standardElementVersion,e(C.ruleStatus(rule))];})):'<p>暂无有效规则引用。</p>')+M.fundingReferencePanel({standardId:id})+M.panel('数据元版本记录',M.table(['版本','名称','说明'],(r.versions||[]).map(function(version){return ['v'+version.version,e(version.name),e(version.reason||'固定历史定义')];})))+M.note);
 };
 M.standardVersionDialog=function(id,changes){
  var field=d.standards.fields.find(function(row){return row.id===id;});if(!field)return;
  var impact=C.impact(id),pending=changes||field.pendingEdit,sourceVersion=field.version;
  var body='<div class="wide">'+M.kv([['数据元',field.name+' · '+field.code],['版本',pending?'v'+field.version+' → v'+(field.version+1):'当前 v'+field.version],['定义',pending&&pending.definition||field.definition],['最小值',bound(pending?pending.minimum:field.minimum)],['最大值',bound(pending?pending.maximum:field.maximum)],['依据文件',C.basisLabel(Object.assign({},field,pending||{}))]])+M.panel('模型字段（标准映射同步显示）',M.table(['模型','字段','已引用版本'],impact.bindings.map(function(row){return [e(row.model),e(row.code),'v'+row.version];})))+M.panel('关联有效质量规则',M.table(['规则','规则版本','已引用标准版本'],impact.rules.map(function(rule){return [e(rule.name),'v'+rule.version,'v'+rule.standardElementVersion];})))+M.fundingReferencePanel({standardId:id})+'<p>资金计划当前配置需要核对新的标准版本；已提交记录和已确认接入快照保留原版本，不自动改写。</p><p>编辑保存将沿用现有规则生成新版本。模型字段保留原引用并提示核对，关联有效规则标记待同步；未关联规则与历史运行保持不变。</p></div>';
  if(!pending)return ui.drawer('数据元版本与关联影响',body+M.panel('版本记录',M.table(['版本','定义','说明'],(field.versions||[]).map(function(version){return ['v'+version.version,e(version.definition||version.name),e(version.reason||'固定历史定义')];})))+M.note);
  M.dialog('保存数据元新版本 · 影响确认',body+M.field('reason','版本变更说明','更新数据元定义（静态示例）','textarea',{required:true,wide:true}),function(values){
   if(field.version!==sourceVersion)return M.error('标准版本已变化，请重新编辑并预览影响。');
   var error=C.publish(id,values.reason,pending);if(error)return M.error(error);ui.closeDrawer();M.render();ui.drawer('数据元更新结果 · 静态示例','<p>'+e(field.name)+' 当前为 v'+field.version+'。本次仅更新评审会话，没有修改业务后台。</p><p>模型字段与标准映射可查看“请核对”；质量规则可先预览差异再确认同步。</p><div class="page-links"><a class="button" href="modeling-native.html?view=standards-mappings">查看标准映射</a><a class="button" href="governance-native.html?view=quality-rule-list&standardId='+encodeURIComponent(id)+'&sync=1">去质量中心预览同步</a></div>');
  });
  document.querySelector('button[form="m-dialog-form"]').textContent='确认保存新版本（示例）';
 };
 M.codeDetail=function(id){var code=d.standards.codes.find(function(row){return row.id===id;});if(!code)return;var refs=C.codeReferences(code.code);ui.drawer('码表详情与引用',M.kv([['名称',code.name],['码表编码',code.code],['版本','v'+code.version],['状态',code.state],['依据文件',C.basisLabel(code)]])+M.panel('码值',M.table(['代码','含义'],(code.values||[]).map(function(row){return [e(row[0]),e(row[1])];})))+M.panel('引用数据元',M.table(['数据元','标准字段','版本'],refs.map(function(field){return [e(field.name),e(field.code),'v'+field.version];})))+M.fundingReferencePanel({codeSet:code.code})+M.note);};
 M.actions['standard-version']=function(id){M.standardVersionDialog(id);};M.actions['code-detail']=M.codeDetail;
}());
(function () {
 'use strict';var M=window.DTS_M;if(!M)return;var C=window.DTS_STANDARD_CHAIN;
 M.standardGraphNodes=function(){
  var nodes=[],add=function(records,kind,x,label){records.forEach(function(record,index){nodes.push({id:record.graphId||record.id,name:label(record),kind:kind,x:x,y:30+index*100});});};
  add(C.data().standardDocuments.map(function(row){return Object.assign({},row,{graphId:'document:'+row.id});}),'制度文件',20,function(row){return row.name+' v'+row.version;});
  add(C.data().standards.codes.map(function(row){return Object.assign({},row,{graphId:'code:'+row.id});}),'码表',230,function(row){return row.name+' v'+row.version;});
  add(C.data().standards.fields,'标准',440,function(row){return row.name+' v'+row.version;});
  var modelIds=window.DTS_MODEL_FLOW.bindingRows().map(function(row){return row.modelId;});
  add(C.data().models.filter(function(row){return modelIds.indexOf(row.id)>=0;}),'模型',650,function(row){return row.name;});
  add(window.DTS_QUALITY_DATA.rules.filter(function(row){return row.standardElementId;}).map(function(row){return Object.assign({},row,{graphId:'quality:'+row.id});}),'质量规则',860,function(row){return row.name+' v'+row.version;});
  return nodes;
 };
 M.standardGraphEdges=function(){
  var edges=[];C.data().standards.fields.forEach(function(field){(field.basisDocuments||[]).forEach(function(ref){edges.push(['document:'+ref.id,field.id]);});var code=C.data().standards.codes.find(function(row){return row.code===field.codeSet;});if(code)edges.push(['code:'+code.id,field.id]);});
  C.data().standards.codes.forEach(function(code){(code.basisDocuments||[]).forEach(function(ref){edges.push(['document:'+ref.id,'code:'+code.id]);});});
  window.DTS_MODEL_FLOW.bindingRows().forEach(function(row){edges.push([row.standardId,row.modelId]);});
  window.DTS_QUALITY_DATA.rules.filter(function(rule){return rule.standardElementId;}).forEach(function(rule){edges.push([rule.standardElementId,'quality:'+rule.id]);});return edges;
 };
}());

(function () {
 'use strict';
 document.addEventListener('DOMContentLoaded',function(){
  var params=new URLSearchParams(location.search),element=params.get('elementId'),code=params.get('codeId'),M=window.DTS_M;
  if(element&&M.view==='standards-fields'){if(M.data.standards.fields.some(function(row){return row.id===element;}))M.elementDetail(element);else window.DTS_UI.toast('未找到所选数据元，台账保持原样。',true);}
  if(code&&M.view==='standards-codes'){if(M.data.standards.codes.some(function(row){return row.id===code;}))M.codeDetail(code);else window.DTS_UI.toast('未找到所选码表，台账保持原样。',true);}
 });
}());
