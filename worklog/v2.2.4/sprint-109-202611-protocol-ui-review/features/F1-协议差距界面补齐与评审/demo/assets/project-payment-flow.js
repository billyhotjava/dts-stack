(function () {
 'use strict';
 var ui=window.DTS_UI,e=ui.escape,P=window.DTS_PAYMENT_FLOW={},state={sample:'baseline',trim:true,dates:true,currency:true,amountMapping:'amount',preview:null,confirmed:null,batches:[],files:[],fileRuns:[]};
 window.DTS_SESSION.attach('projectPaymentFlow',state);P.state=state;
 P.schema=['record_id','project_code','contract_code','record_date','amount','currency','status'];
 P.raw=function(){
  var rows=JSON.parse(JSON.stringify(window.DTS_PROJECT_BUDGET.payments));
  if(state.sample==='mixed'){
   rows=rows.slice(0,7);rows[0].record_date='2026/11/07';rows[0].currency=' 人民币 ';rows[0].amount='200,000.00';
   rows[1].record_date='2026年11月08日';rows[1].project_code=' PRJ-2026-001 ';rows[1].currency='RMB';
   rows[2].amount='待核对';rows[3].project_code='';rows[4].currency='USD';rows[5].record_id=rows[0].record_id;rows[6].record_date='2026-02-30';
  }
  if(state.sample==='schema')rows.forEach(function(row){row.paid_amount=row.amount;delete row.amount;});
  return rows;
 };
 P.standards=function(){var d=window.DTS_MODELING_DATA;return {amount:d.standards.fields.find(function(row){return row.id==='field-amount';}),currency:d.standards.fields.find(function(row){return row.id==='field-currency';}),codes:d.standards.codes.find(function(row){return row.code==='CURRENCY';})};};
 P.signature=function(){var standards=P.standards();return JSON.stringify({standards:standards,recipe:{trim:state.trim,dates:state.dates,currency:state.currency,amountMapping:state.amountMapping,sample:state.sample}});};
 P.batchKey=function(){return state.sample==='mixed'?'PROJECT-PAYMENT-EXCEPTIONS':'PROJECT-PAYMENT-20261111';};
 P.ready=function(){return Boolean(state.confirmed&&state.confirmed.signature===P.signature());};
 P.date=function(value,convert){if(convert===undefined)convert=state.dates;
  var text=String(value),parts=/^(\d{4})-(\d{2})-(\d{2})$/.exec(text);
  if(!parts&&convert){parts=/^(\d{4})[\/年](\d{1,2})[\/月](\d{1,2})日?$/.exec(text);}
  if(!parts)return null;var year=Number(parts[1]),month=Number(parts[2]),day=Number(parts[3]),date=new Date(Date.UTC(year,month-1,day));
  if(date.getUTCFullYear()!==year||date.getUTCMonth()!==month-1||date.getUTCDate()!==day)return null;
  return year+'-'+String(month).padStart(2,'0')+'-'+String(day).padStart(2,'0');
 };
 P.paymentId=function(value,trim){var text=String(value==null?'':value);if(trim!==false)text=text.trim();return text.replace(/^0+(?=\d)/,'');};
 P.evaluate=function(raw,recipe,standards,lines,headers){var map=recipe.mapping||{amount:recipe.amountMapping||'amount'},columns=headers||(raw[0]?Object.keys(raw[0]):[]),missing=P.schema.filter(function(key){return recipe.mapping&&!map[key]||columns.indexOf(map[key]||key)<0;});if(missing.length)return {error:'来源字段发生变化：缺少 '+missing.join('、')+'。请确认映射后重新预览。',rows:[],inputCount:raw.length};if(!raw.length)return {error:'所选来源没有数据行，不能当作成功接入。',rows:[],inputCount:0};if(!standards.amount||!standards.codes||standards.codes.state!=='已发布')return {error:'金额数据元或已发布币种码表不可用，请先核对标准。',rows:[],inputCount:raw.length};
  var ids=Object.create(null);raw.forEach(function(row){var id=P.paymentId(row[map.record_id||'record_id'],recipe.trim);ids[id]=(ids[id]||0)+1;});
  var rows=raw.map(function(original,index){
   var normalized={};P.schema.forEach(function(key){var value=original[map[key]||key];normalized[key]=typeof value==='string'&&recipe.trim?value.trim():value;});
   normalized.record_id=P.paymentId(normalized.record_id,recipe.trim);var issues=[],changes=[];if(ids[String(normalized.record_id)]>1)issues.push('付款流水号重复，需确认业务规则；未自动去重');
   if(!/^\d+$/.test(String(normalized.record_id)))issues.push('付款流水号不符合整数格式');
   if(!window.DTS_PROJECT_BUDGET.projects.some(function(project){return project.code===normalized.project_code;}))issues.push('项目编码缺失或不在项目主档中');
   if(!window.DTS_PROJECT_BUDGET.contracts.some(function(contract){return contract.contract_code===normalized.contract_code&&contract.project_code===normalized.project_code;}))issues.push('合同与项目对应关系需核对');
   var date=P.date(normalized.record_date,recipe.dates);if(date)normalized.record_date=date;else issues.push('付款日期无法识别或不是有效日期');
   var amountText=String(normalized.amount);if(recipe.trim&&/^-?\d{1,3}(,\d{3})+(\.\d{1,2})?$/.test(amountText))amountText=amountText.replace(/,/g,'');
   if(!/^-?\d+(\.\d{1,2})?$/.test(amountText)||!Number.isFinite(Number(amountText)))issues.push('付款金额不是有效的两位小数金额；未改成零');
   else if(Math.abs(Number(amountText))>1000000000000)issues.push('金额超过本地精确预览上限，未近似计算');else{normalized.amount=Number(amountText).toFixed(2);var min=standards.amount.minimum,max=standards.amount.maximum;if(min!=null&&min!==''&&Number(amountText)<Number(min)||max!=null&&max!==''&&Number(amountText)>Number(max))issues.push('付款金额超出数据元约定范围');}
   if(recipe.currency&&['人民币','RMB','cny'].indexOf(normalized.currency)>=0)normalized.currency='CNY';
   if(!standards.codes.values.some(function(value){return value[0]===normalized.currency;}))issues.push('币种不在 CURRENCY 码表中；未换算金额');
   if(normalized.currency!=='CNY')issues.push('当前项目付款分析仅使用人民币；其他币种需另行确认换算，未折算金额');if(normalized.status!=='PAID')issues.push('付款状态不是已支付（PAID），未计入实际付款');
   P.schema.forEach(function(key){var before=original[map[key]||key];if(String(before)!==String(normalized[key]))changes.push(key+': '+before+' → '+normalized[key]);});
   return {line:lines?lines[index]:index+1,original:original,normalized:normalized,issues:issues,changes:changes};
  });
  return {rows:rows,inputCount:raw.length,error:''};
 };
 P.preview=function(){state.preview=Object.assign(P.evaluate(P.raw(),state,P.standards()),{signature:P.signature(),batch:P.batchKey()});};
 P.modelInput=function(fileId){if(fileId)return P.fileInput(fileId);if(!P.ready())return {rows:[],error:'标准化示例尚未确认，或所依据的标准已变化；请返回接入任务重新预览并确认。'};return {rows:JSON.parse(JSON.stringify(state.confirmed.rows)),error:''};};
 function table(headers,rows){return '<div class="table-wrap"><table class="m-table"><thead><tr>'+headers.map(function(value){return '<th>'+e(value)+'</th>';}).join('')+'</tr></thead><tbody>'+rows.map(function(row){return '<tr>'+row.map(function(value){return '<td>'+e(value==null?'—':value)+'</td>';}).join('')+'</tr>';}).join('')+'</tbody></table></div>';}
 function button(label,action,disabled){return '<button type="button" data-payment-action="'+action+'" data-payment-write'+(disabled||ui.isLocked()?' disabled':'')+'>'+e(label)+'</button>';}
 function choice(key,label){return '<label><input type="checkbox" data-payment-option="'+key+'"'+(state[key]?' checked':'')+(ui.isLocked()?' disabled':'')+'> '+e(label)+'</label>';}
 P.render=function(){
  var standards=P.standards(),raw=P.raw(),preview=state.preview,body='<section class="card payment-standardization" data-payment-proposal><h2>项目付款台账受控标准化（新增提案）</h2><p>保留原始贴源数据，按配置产生独立的标准化结果和问题行。本稿仅在浏览器计算示例；没有运行后台模型或写入仓库。</p><p>原始表（拟）：public.ods_project_payment → 标准化表（拟）：public.stg_project_payment → 项目付款明细。标准化结果的编译、调度与执行属于后续开发范围。</p><div class="m-form"><label>评审数据<select id="payment-sample"'+(ui.isLocked()?' disabled':'')+'>'+[['baseline','当前付款台账 · 35行'],['mixed','格式混用与问题行 · 7行固定样例'],['schema','来源字段变化 · amount改为paid_amount']].map(function(row){return '<option value="'+row[0]+'"'+(row[0]===state.sample?' selected':'')+'>'+e(row[1])+'</option>';}).join('')+'</select></label>'+choice('trim','去除字段首尾空格；规范分组金额')+choice('dates','将已识别日期统一为年月日')+choice('currency','按已确认映射将人民币/RMB/cny转为CNY')+'</div><p>约定：付款流水号唯一；合同必须属于所选项目；金额遵守“'+e(standards.amount.name)+' v'+standards.amount.version+'”；币种遵守“CURRENCY v'+standards.codes.version+'”。重复和异常记录保留，不静默丢弃。</p>';
  if(state.sample==='schema')body+='<label>确认金额字段对应关系<select id="payment-amount-mapping"'+(ui.isLocked()?' disabled':'')+'><option value="amount">原映射 amount → amount（来源已缺失）</option><option value="paid_amount"'+(state.amountMapping==='paid_amount'?' selected':'')+'>paid_amount → amount（人工确认新来源字段）</option></select></label>';
  body+='<details><summary>查看原始数据（'+raw.length+'行，保持不变）</summary>'+table(['付款流水号','项目编码','付款日期','原始金额','原始币种'],raw.map(function(row){return [row.record_id,row.project_code,row.record_date,row[state.sample==='schema'?'paid_amount':'amount'],row.currency];}))+'</details><div class="toolbar">'+button('预览标准化结果','preview')+'</div><p id="payment-feedback" role="status"></p>';
  if(preview){if(preview.error)body+='<p class="m-error" role="alert">'+e(preview.error)+'</p>';else{
   var good=preview.rows.filter(function(row){return !row.issues.length;}),issues=preview.rows.filter(function(row){return row.issues.length;});
   body+='<h3>处理前后对照</h3><p data-payment-counts>原始 '+preview.inputCount+' 行；合格 '+good.length+' 行；问题 '+issues.length+' 行。合格行和问题行合计等于原始行数。</p>'+table(['行号','付款流水号','原金额 → 结果金额','原日期 → 结果日期','处理或问题'],preview.rows.map(function(row){return [row.line,row.original.record_id,row.original[state.amountMapping]+' → '+row.normalized.amount,row.original.record_date+' → '+row.normalized.record_date,row.issues.length?row.issues.join('；'):row.changes.join('；')||'无需转换'];}));
   body+='<h3>问题行保留</h3><p>问题表（拟）：public.stg_project_payment_issues。原行号、原值和问题原因保留；可下载后修正，再重新接入。</p>'+button('下载问题行 CSV','issues',!issues.length);
   body+='<label class="payment-confirm"><input id="payment-confirm-scope" type="checkbox"'+(ui.isLocked()?' disabled':'')+'> 我已核对主键及业务规则，确认仅将合格行用于后续示例；问题行继续保留。</label>'+button('确认标准化示例','confirm',!good.length||!window.DTS_SESSION.isPersistent());
  }}
  if(state.confirmed){body+='<p class="notice" data-payment-confirmed>'+ (P.ready()?'标准化示例已确认：'+state.confirmed.rows.length+' 行用于后续加工，'+state.confirmed.issueCount+' 行问题保留。':'依据的标准已变化，请重新预览与确认。')+'</p>';if(P.ready())body+='<a class="button" data-payment-next href="modeling-native.html?view=dimensions-workbench&modelId=model-draft&sourceTask=DEMO_TASK_1">下一步：配置项目付款明细</a>';}
  body+='<p class="small">同一批次的相同配置重复确认会被阻止；规则或来源字段变化会清除旧预览和当前确认结果，重新预览后形成新的评审结果。所有示例只在当前浏览器会话保存。</p></section>';return body;
 };
 P.refresh=function(){var root=document.querySelector('[data-payment-proposal]');if(root)root.outerHTML=P.render();};
 P.invalidate=function(){state.preview=null;state.confirmed=null;window.DTS_SESSION.save();P.refresh();};
 document.addEventListener('change',function(event){var node=event.target;if(node.id==='review-state'){P.refresh();return;}if(ui.isLocked())return;if(node.id==='payment-sample'){state.sample=node.value;state.amountMapping='amount';P.invalidate();}if(node.id==='payment-amount-mapping'){state.amountMapping=node.value;P.invalidate();}if(node.dataset.paymentOption){state[node.dataset.paymentOption]=node.checked;P.invalidate();}});
 document.addEventListener('click',function(event){
  var node=event.target.closest('[data-payment-action]');if(!node||node.disabled||ui.isLocked())return;var action=node.dataset.paymentAction;
  if(action==='preview'){P.preview();window.DTS_SESSION.save();P.refresh();}
  if(action==='issues'){var rows=state.preview.rows.filter(function(row){return row.issues.length;});var csv='\uFEFF原行号,原始数据,问题原因\r\n'+rows.map(function(row){return [row.line,JSON.stringify(row.original),row.issues.join('；')].map(function(value){return '"'+String(value).replace(/"/g,'""')+'"';}).join(',');}).join('\r\n');ui.download('项目付款台账-问题行.csv',csv,'text/csv;charset=utf-8');}
  if(action==='confirm'){
   var output=document.getElementById('payment-feedback'),preview=state.preview;if(!preview||preview.error)return;
   if(!document.getElementById('payment-confirm-scope').checked){output.textContent='请先核对并确认合格行与问题行的处理范围。';return;}
   if(preview.signature!==P.signature()){output.textContent='数据标准已变化，请重新预览。';return;}
   if(state.batches.some(function(batch){return batch.id===preview.batch&&batch.signature===preview.signature;})){output.textContent='该批次已确认，已阻止重复应用；原始数据与已有结果保持不变。';return;}
   var previous=state.confirmed;state.confirmed={batch:preview.batch,signature:preview.signature,rows:preview.rows.filter(function(row){return !row.issues.length;}).map(function(row){return row.normalized;}),issueCount:preview.rows.filter(function(row){return row.issues.length;}).length};state.batches.push({id:preview.batch,signature:preview.signature});if(!window.DTS_SESSION.save()){state.confirmed=previous;state.batches.pop();P.refresh();document.getElementById('payment-feedback').textContent='标准化确认未保存，不能跨页使用本次结果；请恢复浏览器存储后重试。';return;}P.refresh();
  }
 });
 document.addEventListener('DOMContentLoaded',function(){var M=window.DTS_M;if(!M)return;var params=new URLSearchParams(location.search);if(M.view==='dimensions-workbench'&&params.get('sourceTask')==='DEMO_TASK_1'&&params.get('modelId')==='model-draft'){
  M.openModel('model-draft');var context=document.createElement('aside');context.className='notice payment-model-context';context.innerHTML='<strong>项目付款台账的下一步（新增提案）</strong><p>'+e(P.ready()?'已确认 '+state.confirmed.rows.length+' 行标准化示例。点击下方操作后，原有加工表单将使用这批合格行。':'标准化尚未确认，或标准已变化。请返回接入任务核对。')+'</p><a class="button" href="sources.html?view=detail&id=DEMO_TASK_1">返回来源与标准化预览</a>'+button('使用已确认标准化结果（提案）','use-model',!P.ready());document.querySelector('.business-view').prepend(context);
 }});
 document.addEventListener('click',function(event){var node=event.target.closest('[data-payment-action="use-model"]');if(!node||node.disabled||ui.isLocked()||!P.ready())return;var M=window.DTS_M;M.transformation().source='public.stg_project_payment';M.markModelDirty();M.step='implementation';M.workbench();});
}());
