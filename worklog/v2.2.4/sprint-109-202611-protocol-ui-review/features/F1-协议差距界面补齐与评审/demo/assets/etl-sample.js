(function () {
  'use strict';
  // Bounded, in-browser examples only. Never evaluate supplied JavaScript, SQL or scripts.
  var rows = [
    {record_id:1,business_code:'DEMO-001',org_code:'ORG-A',business_month:'2026-11',business_date:'2026-11-01',amount:1200.5,updated_at:'2026-11-12 10:00'},
    {record_id:2,business_code:'DEMO-001',org_code:'ORG-A',business_month:'2026-11',business_date:'2026-11-01',amount:1300,updated_at:'2026-11-13 10:00'},
    {record_id:3,business_code:'DEMO-001',org_code:'ORG-A',business_month:'2026-11',business_date:'2026-11-01',amount:1350,updated_at:'2026-11-13 10:00'},
    {record_id:4,business_code:'DEMO-002',org_code:'ORG-B',business_month:'2026-11',business_date:'2026-11-02',amount:2400,updated_at:'2026-11-12 11:00'},
    {record_id:5,business_code:'DEMO-003',org_code:'ORG-X',business_month:'2026-11',business_date:'2026-11-03',amount:-50,updated_at:'2026-11-12 12:00'},
    {record_id:6,business_code:'DEMO-004',org_code:'ORG-B',business_month:'2026-11',business_date:null,amount:null,updated_at:'2026-11-12 13:00'}
  ];
  var fields=Object.keys(rows[0]);
  function list(value){return String(value||'').split(',').map(function(s){return s.trim();}).filter(Boolean);}
  function fail(message){return {error:message};}
  function validFields(names){return names.length&&names.every(function(n){return fields.indexOf(n)>=0;});}
  function predicate(text){
    var m=String(text).trim().match(/^(\w+)\s*(>=|<=|!=|=|>|<)\s*(-?\d+(?:\.\d+)?|'[^']*')$/);
    if(!m||fields.indexOf(m[1])<0)return null;
    var value=m[3][0]==="'"?m[3].slice(1,-1):Number(m[3]);
    return function(row){var actual=row[m[1]];if(actual===null)return false;switch(m[2]){case '>':return actual>value;case '<':return actual<value;case '>=':return actual>=value;case '<=':return actual<=value;case '!=':return actual!==value;default:return actual===value;}};
  }
  function orderSpec(text){
    var parts=list(text).map(function(s){var m=s.match(/^(\w+)(?:\s+(ASC|DESC))?$/i);return m&&fields.indexOf(m[1])>=0?{field:m[1],desc:(m[2]||'ASC').toUpperCase()==='DESC'}:null;});
    return parts.length&&parts.every(Boolean)?parts:null;
  }
  function compare(spec,nullLast){return function(a,b){
    for(var i=0;i<spec.length;i++){var key=spec[i].field,x=a[key],y=b[key];if(x===y)continue;if(x===null)return nullLast?1:-1;if(y===null)return nullLast?-1:1;return (x<y?-1:1)*(spec[i].desc?-1:1);}return 0;
  };}
  function project(data,names){return data.map(function(r){var out={};names.forEach(function(n){out[n]=r[n];});return out;});}
  function result(data,sql,extras){return Object.assign({rows:data,input:rows.length,rejected:0,sql:sql,branches:[],notes:[]},extras||{});}
  function preview(kind,c){
    var data=rows.map(function(r){return Object.assign({},r);}),names,check,spec,key;
    if(c['输入模型']&&c['输入模型']!=='ods_demo_business')return fail('本地样例仅提供 ods_demo_business。当前配置保留，未读取其他模型或业务连接。');
    if(kind==='输入'||kind==='查询'||kind==='输出'){
      names=list(c['读取字段']||c['查询字段']||c['输出字段']);if(!validFields(names))return fail('字段必须选自下方输入样例；使用英文逗号分隔。');
      if(kind==='查询'){check=predicate(c['查询条件']);if(!check)return fail('样例条件支持：字段 + 比较符 + 数字或单引号文本，例如 amount > 0。');data=data.filter(check);}
      return result(project(data,names),'SELECT '+names.join(', ')+' FROM ods_demo_business'+(kind==='查询'?' WHERE '+c['查询条件']:''),{rejected:rows.length-data.length,notes:kind==='输出'?['仅预览字段和写入策略，没有写入目标表。']:[]});
    }
    if(kind==='转换'){
      var source=c['来源字段'],target=c['目标字段'],expr=c['处理表达式'].trim(),factor=expr.match(/^(\w+)\s*\*\s*(-?\d+(?:\.\d+)?)$/),cast=expr.match(/^cast\((\w+) as (numeric\(18,2\)|varchar\(64\)|date)\)$/i);
      if(fields.indexOf(source)<0||!/^[a-zA-Z_]\w*$/.test(target))return fail('请选择存在的来源字段，并填写合法的目标字段编码。');
      if(!factor&&!cast)return fail('此静态样例仅支持字段乘数或 CAST 类型转换；其他表达式保留在配置中，需真实引擎验证。');
      if((factor||cast)[1]!==source)return fail('表达式的来源字段与“来源字段”不一致。');
      if(cast&&cast[2].toLowerCase()!==c['数据类型'].toLowerCase())return fail('CAST 结果类型与“数据类型”不一致。');
      for(var i=0;i<data.length;i++){
        var value=data[i][source],converted=value;
        if(value!==null){
          if(factor)converted=Number(value)*Number(factor[2]);
          else if(c['数据类型']==='numeric(18,2)')converted=Number(value);
          else if(c['数据类型']==='varchar(64)')converted=String(value);
          else if(!/^\d{4}-\d{2}-\d{2}$/.test(String(value)))return fail('record_id='+data[i].record_id+' 不能转换为日期；配置和输入保留。');
          if(typeof converted==='number'&&!Number.isFinite(converted))return fail('record_id='+data[i].record_id+' 数值转换失败。');
          if(typeof converted==='number')converted=Math.round(converted*100)/100;
        }
        data[i][target]=converted;
      }
      return result(data,'SELECT *, '+expr+' AS '+target+' FROM ods_demo_business',{notes:['NULL 保持为空；类型转换错误会停止本次样例预览。']});
    }
    if(kind==='去重'){
      names=list(c['去重字段']);spec=orderSpec(c['排序字段']);key=c['稳定唯一字段'];
      if(!validFields(names)||!spec)return fail('去重字段或排序字段无效。排序支持 updated_at DESC 等多列规则。');
      if(key!=='record_id')return fail('请选择输入中唯一且非空的稳定字段 record_id，用于打破相同排序值。');
      spec.push({field:key,desc:c['唯一字段排序']==='降序'});data.sort(compare(spec,true));var seen={};
      if(c['保留规则']==='保留排序后最后一条')data.reverse();
      data=data.filter(function(r){var k=JSON.stringify(names.map(function(n){return r[n];}));if(seen[k])return false;seen[k]=true;return true;});
      return result(data,'ROW_NUMBER() OVER (PARTITION BY '+names.join(', ')+' ORDER BY '+c['排序字段']+', '+key+(c['唯一字段排序']==='降序'?' DESC':' ASC')+')',{rejected:rows.length-data.length,notes:['同一业务编码有三条输入，其中两条更新时间相同；稳定唯一字段决定保留哪一条。','保留规则作用于排序后的组内记录；最终展示顺序由排序算子单独定义。']});
    }
    if(kind==='过滤'||kind==='拆分'){
      check=predicate(c[kind==='过滤'?'过滤条件':'拆分条件']);if(!check)return fail('无法识别条件。样例支持 amount > 0、amount >= 1000 等单条件。');
      if(kind==='过滤'){var accepted=data.filter(check),rejected=data.filter(function(r){return !check(r);});return result(accepted,'SELECT * FROM ods_demo_business WHERE '+c['过滤条件'],{rejected:rejected.length,branches:c['不满足条件处理']==='写入异常输出'?[{name:'异常输出',rows:rejected}]:[]});}
      var check2=predicate(c['第二分支条件']);if(!check2)return fail('第二分支条件无法识别。');
      var targets=[c['匹配输出'],c['第二分支输出'],c['其余输出']];if(new Set(targets).size!==3)return fail('三个输出名称必须不同，避免覆盖。');
      var branches=targets.map(function(t){return {name:t,rows:[]};});data.forEach(function(r){branches[check(r)?0:check2(r)?1:2].rows.push(r);});
      return result(data,'CASE WHEN '+c['拆分条件']+' THEN '+targets[0]+' WHEN '+c['第二分支条件']+' THEN '+targets[1]+' ELSE '+targets[2]+' END',{branches:branches,notes:['按分支从上到下首次匹配；每条记录只进入一个输出。NULL 与未匹配记录进入其余输出。']});
    }
    if(kind==='合并'){
      if(c['输入模型列表'].trim()!=='ods_demo_business_a\nods_demo_business_b')return fail('此样例使用两个固定输入：ods_demo_business_a 和 ods_demo_business_b，各占一行。');
      if(c['字段对应'].trim()!=='a.business_code → business_code\nb.code → business_code')return fail('样例字段对应应为 a.business_code → business_code、b.code → business_code（各占一行）。');
      data=[{business_code:'DEMO-001',amount:1300},{business_code:'DEMO-002',amount:2400},{business_code:'DEMO-002',amount:2400},{business_code:'DEMO-005',amount:80}];
      if(c['合并方式']==='按完整行去重'){var keys=new Set();data=data.filter(function(r){var k=JSON.stringify(r);if(keys.has(k))return false;keys.add(k);return true;});}
      return result(data,'SELECT business_code, amount FROM ods_demo_business_a '+(c['合并方式']==='保留全部记录'?'UNION ALL':'UNION')+' SELECT code AS business_code, amount FROM ods_demo_business_b',{input:4,rejected:4-data.length,notes:['输入 A：DEMO-001 / 1300、DEMO-002 / 2400；输入 B（code 列）：DEMO-002 / 2400、DEMO-005 / 80。','同名 amount 字段沿用对应；异名编码按字段对应映射。完整行去重按全部结果字段比较。']});
    }
    if(kind==='排序'){
      names=list(c['排序字段']);if(!validFields(names))return fail('排序字段不存在，请使用输入样例的字段编码。');
      spec=names.map(function(n){return {field:n,desc:c['排序方向']==='降序'};});data.sort(compare(spec,c['空值位置']==='空值在后'));
      return result(data,'SELECT * FROM ods_demo_business ORDER BY '+names.map(function(n){return n+(c['排序方向']==='降序'?' DESC':' ASC')+(c['空值位置']==='空值在后'?' NULLS LAST':' NULLS FIRST');}).join(', '),{notes:['此处定义最终结果排序，独立于去重保留顺序。']});
    }
    if(kind==='统计'){
      names=list(c['分组字段']);if(!validFields(names)||fields.indexOf(c['统计字段'])<0||!/^[a-zA-Z_]\w*$/.test(c['结果字段']))return fail('分组、统计字段或结果字段编码无效。');
      if(['SUM','AVG','MAX','MIN'].indexOf(c['统计函数'])>=0&&['amount','record_id'].indexOf(c['统计字段'])<0)return fail('本地数值聚合样例请选择 amount 或 record_id；文本字段可使用 COUNT / COUNT DISTINCT。');
      var groups={};data.forEach(function(r){var k=JSON.stringify(names.map(function(n){return r[n];}));if(!groups[k])groups[k]=[];groups[k].push(r);});
      data=Object.keys(groups).map(function(k){var group=groups[k],values=group.map(function(r){return r[c['统计字段']];}).filter(function(v){return v!==null;}),out=project(group.slice(0,1),names)[0],fn=c['统计函数'];
        out[c['结果字段']]=fn==='COUNT'?values.length:fn==='COUNT DISTINCT'?new Set(values).size:!values.length?null:fn==='SUM'?values.reduce(function(a,b){return a+b;},0):fn==='AVG'?values.reduce(function(a,b){return a+b;},0)/values.length:fn==='MAX'?Math.max.apply(null,values):Math.min.apply(null,values);return out;});
      return result(data,'SELECT '+names.join(', ')+', '+c['统计函数']+'('+c['统计字段']+') AS '+c['结果字段']+' FROM ods_demo_business GROUP BY '+names.join(', '),{notes:['COUNT 仅统计非空值；COUNT DISTINCT 按非空值去重。']});
    }
    if(kind==='连接'){
      if(c['左输入模型']!=='ods_demo_business'||c['右输入模型']!=='dim_demo_org'||c['关联字段'].trim()!=='left.org_code = right.org_code')return fail('样例关联固定为 ods_demo_business 与 dim_demo_org，条件为 left.org_code = right.org_code。');
      if(c['输出字段'].trim()!=='left.business_code, right.org_name')return fail('样例输出字段为 left.business_code, right.org_name。');
      var dimension=[{org_code:'ORG-A',org_name:'示例机构 A'},{org_code:'ORG-B',org_name:'示例机构 B'},{org_code:'ORG-C',org_name:'示例机构 C'}],joined=[],join=c['连接方式'];
      data.forEach(function(r){var match=dimension.find(function(d){return d.org_code===r.org_code;});if(match||join==='左连接'||join==='全连接')joined.push({business_code:r.business_code,org_name:match?match.org_name:null});});
      if(join==='右连接'||join==='全连接')dimension.forEach(function(d){if(!data.some(function(r){return r.org_code===d.org_code;}))joined.push({business_code:null,org_name:d.org_name});});
      return result(joined,'SELECT left.business_code, right.org_name FROM ods_demo_business left '+({'内连接':'INNER','左连接':'LEFT','右连接':'RIGHT','全连接':'FULL'})[join]+' JOIN dim_demo_org right ON left.org_code = right.org_code',{notes:['关联字典包含 ORG-A、ORG-B 和无业务记录的 ORG-C；ORG-X 无字典匹配。']});
    }
    if(kind==='批量加载'){
      var size=Number(c['批次大小']);if(!Number.isInteger(size)||size<1||size>10000)return fail('样例批次大小须为 1～10000 的整数。');
      if(c['写入方式']==='按主键更新'&&c['写入主键']!=='record_id')return fail('按主键更新时，请选择样例唯一主键 record_id。');
      return result(data,'-- 目标：'+c['目标模型']+'；策略：'+c['写入方式']+'；批次大小：'+size,{notes:['预计 '+Math.ceil(data.length/size)+' 个样例批次；仅展示分批计划，不写数据库。','加载成功与提交水位需由真实执行确认，此处没有提交批次。']});
    }
    return fail('当前节点类型不支持样例预览。');
  }
  window.DTS_ETL_SAMPLE={rows:rows,fields:fields,preview:preview};
}());
