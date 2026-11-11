(function () {
 'use strict';
 var F=window.DTS_MODEL_FLOW={};
 F.standard=function(field){return window.DTS_MODELING_DATA.standards.fields.find(function(standard){return standard.id===field.standardElementId;});};
 F.bindingValue=function(field){return field.standardElementId?field.standardElementId+'@'+field.standardElementVersion:'';};
 F.typeIssue=function(field,standard){
  if(!standard)return '';
  var left=String(field.type).toUpperCase().split('(')[0],right=String(standard.dataType).toUpperCase().split('(')[0],text=['STRING','VARCHAR','CHAR','TEXT'];
  return left===right||(text.indexOf(left)>=0&&text.indexOf(right)>=0)?'':'数据类型不一致：字段为 '+field.type+'，标准为 '+standard.dataType+'，请核对。';
 };
 F.bindingStatus=function(field){var standard=F.standard(field);return !field.standardElementId?'UNBOUND':!standard?'UNKNOWN':Number(field.standardElementVersion)!==Number(standard.version)?'STALE':F.typeIssue(field,standard)?'TYPE_MISMATCH':'CURRENT';};
 F.bindField=function(field,value){
  if(!value||value==='—'){delete field.standardElementId;delete field.standardElementVersion;delete field.referenceCode;delete field.referenceCodeVersion;field.standard='—';return '';}
  var parts=value.split('@'),standard=window.DTS_MODELING_DATA.standards.fields.find(function(row){return row.id===parts[0];});
  if(!standard||Number(parts[1])!==Number(standard.version))return '请选择当前目录中的数据元版本。';
  var issue=F.typeIssue(field,standard);if(issue)return issue;
  field.standardElementId=standard.id;field.standardElementVersion=Number(standard.version);field.standard=standard.name+' v'+standard.version;
  var code=window.DTS_MODELING_DATA.standards.codes.find(function(row){return row.code===standard.codeSet;});
  field.referenceCode=code?code.code:'';field.referenceCodeVersion=code?code.version:null;return '';
 };
 F.bindingRows=function(){
  var rows=[];
  window.DTS_MODELING_DATA.models.forEach(function(model){model.fields.filter(function(field){return field.standardElementId;}).forEach(function(field){
   var standard=F.standard(field),id=model.id==='model-draft'&&field.name==='record_id'?'mapping-id':model.id==='model-published'&&field.name==='total_amount'?'mapping-published':model.id==='model-draft'&&field.name==='amount'?'mapping-amount':'binding:'+model.id+':'+field.name;
   rows.push({id:id,modelId:model.id,model:model.name,code:field.name,name:field.label,standard:standard?standard.name:'未找到的数据元',standardId:field.standardElementId,dataType:field.type,version:field.standardElementVersion,state:model.state,status:F.bindingStatus(field)});
  });});return rows;
 };
 F.references=function(id){return F.bindingRows().filter(function(row){return row.standardId===id;});};
 var M=window.DTS_M;if(!M)return;var e=M.e,d=M.data;
 M.bindingOptions=function(field){
  var value=F.bindingValue(field),status=F.bindingStatus(field),current=F.standard(field),html='<option value="">不关联</option>';
  if(value&&status!=='CURRENT'&&status!=='TYPE_MISMATCH')html+='<option selected disabled value="'+e(value)+'">'+e(field.standard||'已关联标准')+'（'+e(current?'当前 v'+current.version+'，请核对':'当前列表未找到，请核对')+'）</option>';
  return html+d.standards.fields.map(function(standard){var option=standard.id+'@'+standard.version;return '<option value="'+e(option)+'"'+(option===value?' selected':'')+'>'+e(standard.name+' · '+standard.code+' · v'+standard.version)+'</option>';}).join('');
 };
 M.fieldEditor=function(model,readonly){
  var rules=window.DTS_FIELD_RULES,dimension=['维度','维度表'].indexOf(model.type)>=0,scope=dimension?'dimension':'model',preferences=d.fieldDisplayPreferences[scope]?rules.normalizeFieldColumnPreferences(d.fieldDisplayPreferences[scope],dimension):{order:rules.availableFieldColumns(dimension),visible:rules.availableFieldColumns(dimension)};
  d.fieldDisplayPreferences[scope]=preferences;
  var labels=rules.FIELD_COLUMN_LABELS,columns=preferences.order.filter(function(key){return preferences.visible.indexOf(key)>=0;}),input=function(field,index,key,label,type){return '<input data-m-field="'+key+'" data-index="'+index+'" data-m-mutate aria-label="'+e(label)+index+'" type="'+(type||'text')+'" value="'+e(field[key]==null?'':field[key])+'"'+(type==='number'?' min="0" step="1"':'')+'>';};
  var settings='<details class="model-field-settings"'+(M.fieldSettingsOpen?' open':'')+'><summary>字段显示设置</summary><p>隐藏或调整列只影响本次静态评审显示，不删除字段值。</p><ul>'+preferences.order.map(function(key,index){return '<li><label><input type="checkbox" data-m-column="'+key+'" aria-label="显示'+e(labels[key])+'"'+(preferences.visible.indexOf(key)>=0?' checked':'')+(key==='name'?' disabled data-m-fixed="true"':'')+'>'+e(labels[key])+'</label>'+M.btn('上移','field-column-up',key,index===0)+M.btn('下移','field-column-down',key,index===preferences.order.length-1)+'</li>';}).join('')+'</ul>'+M.btn('恢复默认列','field-column-reset')+'</details>';
  var body=M.table(columns.map(function(key){return labels[key];}),model.fields.map(function(field,index){
   var current=F.standard(field),status=F.bindingStatus(field),cells={seq:index+1,name:input(field,index,'name','字段名'),displayName:input(field,index,'label','字段中文名'),dataType:'<select data-m-field="type" data-index="'+index+'" data-m-mutate aria-label="字段类型'+index+'">'+['STRING','BOOLEAN','INT','BIGINT','DECIMAL','DATE','TIMESTAMP','TIMESTAMPTZ','JSONB'].map(function(type){return '<option'+(field.type===type?' selected':'')+'>'+type+'</option>';}).join('')+'</select>',primaryKey:'<input type="checkbox" data-m-field="pk" data-index="'+index+'" data-m-mutate aria-label="主键'+index+'"'+(field.pk?' checked':'')+'>',nullable:'<input type="checkbox" data-m-field="nonNull" data-index="'+index+'" data-m-mutate aria-label="非空'+index+'"'+(!field.nullable?' checked':'')+'>',allowNull:'<input type="checkbox" data-m-field="nullable" data-index="'+index+'" data-m-mutate aria-label="允许为空'+index+'"'+(field.nullable?' checked':'')+'>',dimensionAttributeCode:input(field,index,'dimensionAttributeCode','维度属性编码'),role:'<select data-m-field="role" data-index="'+index+'" data-m-mutate aria-label="字段作用'+index+'">'+[['KEY','键（KEY）'],['ATTRIBUTE','属性'],['TIME','时间'],['MEASURE','度量']].map(function(row){return '<option value="'+row[0]+'"'+(field.role===row[0]?' selected':'')+'>'+row[1]+'</option>';}).join('')+'</select>',standard:'<select data-m-field="standard" data-index="'+index+'" data-m-mutate aria-label="数据元标准'+index+'">'+M.bindingOptions(field)+'</select><small class="'+(status==='CURRENT'||status==='UNBOUND'?'':'m-error')+'" data-binding-status="'+status+'">'+e(status==='UNBOUND'?'未关联':status==='CURRENT'?'当前版本 v'+field.standardElementVersion:status==='STALE'?'已引用 v'+field.standardElementVersion+'；当前 v'+current.version+'，请核对':status==='TYPE_MISMATCH'?F.typeIssue(field,current):'标准未找到，请核对')+'</small>',securityLevel:'<select data-m-field="securityLevel" data-index="'+index+'" data-m-mutate aria-label="字段密级'+index+'">'+[['PUBLIC','公开'],['INTERNAL','内部'],['SECRET','秘密'],['CONFIDENTIAL','机密']].map(function(row){return '<option value="'+row[0]+'"'+(field.securityLevel===row[0]?' selected':'')+'>'+row[1]+'</option>';}).join('')+'</select>',sourceFieldRef:e(field.sourceFieldRef||'未关联'),rawType:e(field.rawType||'未提供物理声明（模型类型 '+field.type+'）'),lengthPrecision:e(field.rawType&&/\((\d+)(?:\s*,\s*(\d+))?\)/.test(field.rawType)?field.precision?'精度 '+field.precision+' / 小数位 '+field.scale:'长度 '+field.length:'未限定或不适用'),generationDefault:e(field.defaultValue?'默认值：'+field.defaultValue:'未提供声明，请结合结构预检核对'),referenceCode:e(field.referenceCode?field.referenceCode+' · v'+field.referenceCodeVersion:'未关联'),redundancy:e(field.redundant?field.redundancySourceRef||'待完善来源':'非冗余字段'),actions:M.btn('删除字段','model-field-remove',String(index),readonly,true)};
   return columns.map(function(key){return cells[key];});
  }));
  return '<section class="model-field-editor">'+settings+'<div class="m-toolbar"><label>插入行数 <input id="m-insert-count" aria-label="插入行数" type="number" min="1" max="20" value="1" data-m-mutate></label>'+M.btn('插入字段','model-field-add','',readonly,true)+M.btn('移除空白字段','model-field-clear','',readonly,true)+M.btn('导入字段','model-field-import','',readonly,true)+'<label>批量字段密级 <select id="m-batch-classification" aria-label="批量设置字段密级" data-m-mutate><option value="">请选择并应用到全部字段</option>'+[['PUBLIC','公开'],['INTERNAL','内部'],['SECRET','秘密'],['CONFIDENTIAL','机密']].map(function(row){return '<option value="'+row[0]+'">'+row[1]+'</option>';}).join('')+'</select></label></div>'+body+'</section>';
 };
 M.mappingEditor=function(id){
  var row=id?F.bindingRows().find(function(item){return item.id===id;}):null,models=d.models.filter(function(model){return model.state==='草稿'||row&&model.id===row.modelId;}),selected=row?row.modelId:models.length?models[0].id:'';
  var fields=function(modelId){var model=d.models.find(function(item){return item.id===modelId;});return (model?model.fields:[]).map(function(field){return [field.name,field.label+' · '+field.name];});};
  M.dialog(row?'编辑标准映射':'新建标准映射',M.field('modelId','所属模型',models.map(function(model){return [model.id,model.name];}),'select',{value:selected,disabled:!!row,required:true})+M.field('code','模型字段',fields(selected),'select',{value:row&&row.code,disabled:!!row,required:true})+M.field('standardId','数据元标准',[['','不关联']].concat(d.standards.fields.map(function(standard){return [standard.id+'@'+standard.version,standard.name+' · '+standard.code+' · v'+standard.version];})),'select',{value:row?row.standardId+'@'+row.version:''}),function(values){
   var model=d.models.find(function(item){return item.id===(row?row.modelId:values.modelId);}),field=model&&model.fields.find(function(item){return item.name===(row?row.code:values.code);});
   if(!model||model.state!=='草稿'||!field)return M.error('请选择可维护的草稿模型字段。');
   var issue=F.bindField(field,values.standardId);if(issue)return M.error(issue);
   delete M.modelDrafts[model.id];window.DTS_SESSION.save();window.DTS_UI.closeDrawer();M.render();
  });
  var select=document.getElementById('m-modelId');select.addEventListener('change',function(){document.getElementById('m-code').innerHTML=fields(select.value).map(function(field){return '<option value="'+e(field[0])+'">'+e(field[1])+'</option>';}).join('');});
 };
 M.actions['field-column-up']=function(key){var scope=['维度','维度表'].indexOf(M.model.type)>=0?'dimension':'model';d.fieldDisplayPreferences[scope]=window.DTS_FIELD_RULES.moveFieldColumn(d.fieldDisplayPreferences[scope],key,-1);M.fieldSettingsOpen=true;M.workbench();};
 M.actions['field-column-down']=function(key){var scope=['维度','维度表'].indexOf(M.model.type)>=0?'dimension':'model';d.fieldDisplayPreferences[scope]=window.DTS_FIELD_RULES.moveFieldColumn(d.fieldDisplayPreferences[scope],key,1);M.fieldSettingsOpen=true;M.workbench();};
 M.actions['field-column-reset']=function(){d.fieldDisplayPreferences[['维度','维度表'].indexOf(M.model.type)>=0?'dimension':'model']=window.DTS_FIELD_RULES.defaultFieldColumns(['维度','维度表'].indexOf(M.model.type)>=0);M.fieldSettingsOpen=true;M.workbench();};
 M.actions['model-field-clear']=function(){if(!M.modelPermission())return;M.model.fields=M.model.fields.filter(function(field){return field.name.trim()||field.label.trim();});M.markModelDirty();M.workbench();};
 document.addEventListener('change',function(event){var el=event.target;
  if(el.hasAttribute('data-m-column')){var scope=['维度','维度表'].indexOf(M.model.type)>=0?'dimension':'model',preferences=d.fieldDisplayPreferences[scope],key=el.dataset.mColumn;preferences.visible=el.checked?preferences.visible.concat([key]):preferences.visible.filter(function(value){return value!==key;});M.fieldSettingsOpen=true;M.workbench();}
  if(el.id==='m-batch-classification'&&el.value&&M.modelPermission()){M.model.fields.forEach(function(field){field.securityLevel=el.value;});M.markModelDirty();M.workbench();}
 });
}());
