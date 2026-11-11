(function () {
 'use strict';var G=window.DTS_G;if(!G)return;var Q=window.DTS_Q,C=window.DTS_STANDARD_CHAIN,e=G.e,ui=window.DTS_UI;
 Q.standardSummary=function(rule){
  if(!rule.standardElementId)return '未关联数据元';var field=C.data().standards.fields.find(function(row){return row.id===rule.standardElementId;});return (field?field.name:'未找到标准')+' · 引用 v'+rule.standardElementVersion+(C.ruleStatus(rule)==='STALE'?' → 当前 v'+field.version+'，待同步':C.ruleStatus(rule)==='UNKNOWN'?' · 标准未找到，请人工处理':' · 当前版本');
 };
 Q.standardFields=function(rule){
  var value=rule.standardElementId?rule.standardElementId+'@'+rule.standardElementVersion:'',options=[['','不关联，独立维护规则']];
  if(value&&C.ruleStatus(rule)!=='CURRENT')options.push([value,'已引用标准 v'+rule.standardElementVersion+'（当前版本已变化，请核对）',true]);
  options=options.concat(C.data().standards.fields.map(function(field){return [field.id+'@'+field.version,field.name+' · '+field.code+' · v'+field.version];}));
  return G.field('standardElementId','关联数据元（可选）',options,'select',{value:value})+G.field('standardCheck','标准检查方式',[['','人工维护'],['required','必填检查'],['range','金额范围'],['code','码值检查']],'select',{value:rule.standardCheck||''})+Q.btn('按标准生成检测 SQL','standard-sql','',false,true)+'<p>关联标准固定到所选版本。仅修改其他元数据不会自动升级标准引用；标准升级后，先预览差异再同步。这里不执行检测或清洗。</p>';
 };
 Q.syncPreview=function(id){
  var standardId=G.params.get('standardId'),rules=Q.data.rules.filter(function(rule){return (!id||rule.id===id)&&(!standardId||rule.standardElementId===standardId)&&rule.enabled&&rule.status==='已发布'&&C.ruleStatus(rule)==='STALE';}),expected=rules.map(function(rule){var field=C.data().standards.fields.find(function(row){return row.id===rule.standardElementId;});return {id:rule.id,ruleVersion:rule.version,standardVersion:field.version};});
  if(!rules.length)return G.dialog('标准同步预览','<p>当前没有满足条件的待同步规则。独立规则、停用规则和历史运行不受本次操作影响。</p>');
  var body='<div class="wide"><p>以下差异来自当前静态标准定义，未校验或执行 SQL；确认后只更新本浏览器会话。</p>'+rules.map(function(rule){var preview=C.rulePreview(rule);return '<section class="card"><label><input type="checkbox" data-standard-sync-rule value="'+e(rule.id)+'" checked data-g-mutate>'+e(rule.name)+' · 规则 v'+rule.version+'</label><p>'+e(Q.standardSummary(rule))+'</p><h3>同步前</h3><pre>'+e(rule.sql)+'</pre><h3>同步后预览</h3>'+(preview.error?'<p class="m-error">'+e(preview.error)+'</p>':'<pre>'+e(preview.sql)+'</pre>')+'</section>';}).join('')+'</div>';
  G.dialog('标准变更 → 质量规则同步预览',body,function(){
   var ids=Array.from(document.querySelectorAll('[data-standard-sync-rule]:checked')).map(function(node){return node.value;}),conflict=expected.some(function(snapshot){if(ids.indexOf(snapshot.id)<0)return false;var rule=Q.rule(snapshot.id),field=rule&&C.data().standards.fields.find(function(row){return row.id===rule.standardElementId;});return !rule||!field||rule.version!==snapshot.ruleVersion||field.version!==snapshot.standardVersion;});
   if(conflict)return G.error('标准或规则已变化，请重新打开预览后确认。');var error=C.syncRules(ids);if(error)return G.error(error);ui.closeDrawer();G.render();ui.toast('规则示例已同步，历史规则版本与运行记录保留；未发布真实规则。');
  });
  document.querySelector('button[form="g-dialog-form"]').textContent='确认同步（示例）';
 };
 G.actions['q-standard-sync']=function(id){Q.syncPreview(id);};
 G.actions['q-standard-sql']=function(){
  var form=document.getElementById('q-rule-form'),values=Object.fromEntries(new FormData(form).entries()),field=C.data().standards.fields.find(function(row){return row.id===(values.standardElementId||'').split('@')[0];});if(!field)return Q.error('请选择关联数据元。');var preview=C.rulePreview({standardElementId:field.id,standardCheck:values.standardCheck,datasetId:values.datasetId});if(preview.error)return Q.error(preview.error);document.getElementById('g-sql').value=preview.sql;Q.error('');
 };
 document.addEventListener('DOMContentLoaded',function(){if(G.view==='quality-rule-list'&&G.params.get('sync')==='1')Q.syncPreview();});
}());
