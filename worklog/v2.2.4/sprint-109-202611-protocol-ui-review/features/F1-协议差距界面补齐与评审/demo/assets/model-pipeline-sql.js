(function(){
 'use strict';var P=window.DTS_MODEL_PIPELINE;if(!P)return;
 function ident(s){return /^[A-Za-z_][A-Za-z0-9_]*$/.test(String(s))?String(s):'invalid_identifier';}
 function literal(value){return typeof value==='number'?String(value):"'"+String(value).replace(/'/g,"''")+"'";}
 function name(id){return 'step_'+ident(id);}
 P.sql=function(model,selected){var graph=P.graph(model),output=selected||graph.nodes.filter(function(n){return n.kind==='OUTPUT';}).slice(-1)[0].id,part=P.ancestors(graph,output);if(part.error)return '-- '+part.error;var sql=[];
  part.nodes.forEach(function(n){var c=P.nodeConfig(n,model),from=n.inputs&&n.inputs[0]?name(n.inputs[0]):'',body='select * from '+from;
   if(n.kind==='SOURCE'){var table=(c.relation||'public.ods_file_payment').split('.').pop();body="select * from {{ source('ods', '"+ident(table)+"') }}";}
   if(n.kind==='FILTER')body+='\nwhere '+(c.rules||[]).map(function(r){return ident(String(r.field).replace(/^src_\d+\./,''))+' '+({EQ:'=',NE:'<>',GT:'>',GTE:'>=',LT:'<',LTE:'<=',IS_NULL:'is null',IS_NOT_NULL:'is not null'}[r.operator]||'=')+(['IS_NULL','IS_NOT_NULL'].indexOf(r.operator)>=0?'':' '+literal(r.valueType==='NUMBER'?Number(r.value):r.value));}).join(' and ');
   if(n.kind==='CLEAN'){var rules=(c.rules||[]).map(function(r){var field=ident(r.field),expression=field;if(r.op==='trim')expression='trim('+field+')';if(r.op==='emptyNull')expression="nullif(trim("+field+"), '')";if(r.op==='upper'||r.op==='lower')expression=r.op+'('+field+')';if(r.op==='coalesce')expression='coalesce('+field+', '+literal(r.arg)+')';if(r.op==='number'||r.op==='date'||r.op==='lookup')expression=field+' /* '+({number:'按金额格式及精度校验后转换；异常行单列',date:'按允许格式及日历有效性解析；异常行单列',lookup:'按已固定码表版本映射'}[r.op])+' */';return expression+' as '+field;});body='-- 清洗表达式结构示意；安全解析与异常分流仍需真实编译器认证\nselect *,\n  '+(rules.join(',\n  ')||'/* 尚未配置清洗 */')+'\nfrom '+from;}
   if(n.kind==='MAP'&&(c.fieldMappings||[]).length)body='select '+c.fieldMappings.map(function(m){return ident(String(m.sourceField).replace(/^src_\d+\./,''))+' as '+ident(m.targetField);}).join(', ')+' from '+from;
   if(n.kind==='DEDUP')body='select * from (\n select *, row_number() over (partition by '+(c.keys||[]).map(ident).join(', ')+' order by '+ident(c.orderBy)+' '+c.direction+' nulls '+c.nulls+', '+ident(c.tie)+' asc) as __keep\n from '+from+'\n) ranked where __keep = 1';
   if(n.kind==='JOIN'){var j=(c.joins||[])[0]||{};body='select a.*, d.name as project_name\nfrom '+from+" a\n"+(j.type||'LEFT')+" join {{ ref('dim_project') }} d on a."+ident(String(j.leftField||'project_code').replace(/^src_\d+\./,''))+' = d.'+ident(String(j.rightField||'code').replace(/^src_\d+\./,''));}
   if(n.kind==='AGGREGATE'){var groups=(c.groupBy||[]).map(ident);body='select '+groups.concat((c.aggregations||[]).map(function(r){return ident(r.function)+'('+ident(String(r.sourceField).replace(/^src_\d+\./,''))+') as '+ident(r.targetField);})).join(', ')+'\nfrom '+from+(groups.length?'\ngroup by '+groups.join(', '):'');}
   if(n.kind==='UNION')body='select * from '+from+'\nunion'+(c.mode==='ALL'?' all':'')+'\nselect * from '+name(n.inputs[1]);
   if(n.kind==='WINDOW')body='select *, row_number() over (partition by '+ident(c.partition)+' order by '+ident(c.orderBy)+' '+c.direction+') as '+ident(c.output)+'\nfrom '+from;
   if(n.kind==='SORT')body+='\norder by '+ident(c.field)+' '+c.direction+' nulls '+c.nulls;
   if(n.kind==='SPLIT')body+='\n-- 显式分流：'+ident(c.field)+' '+c.operator+' '+literal(c.value)+'；匹配和其余输出独立定位';
   if(n.kind==='OUTPUT')body+='\n-- 输出 '+(c.target||model.code)+'；物理部署和数据运行另行发起';
   sql.push(name(n.id)+' as (\n'+body.split('\n').map(function(l){return '  '+l;}).join('\n')+'\n)');
  });return '-- SQL结构预览（静态）：未执行真实编译，含说明占位；不可直接作为生产SQL\n'+"{{ config(materialized='"+window.DTS_IMPLEMENTATION_SETTINGS.settings(model).materialization+"') }}\nwith "+sql.join(',\n')+'\nselect * from '+name(output)+';';
 };
}());
