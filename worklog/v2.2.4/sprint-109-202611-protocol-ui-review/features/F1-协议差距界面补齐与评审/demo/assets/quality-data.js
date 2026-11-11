(function () {
 'use strict';
 window.DTS_QUALITY_DATA = {
  datasets: [
   {id:'orders',name:'项目付款明细',schema:'demo_lake',table:'dwd_project_payment',domain:'项目资金域'},
   {id:'intake',name:'示例待检测表',schema:'demo_lake',table:'demo_intake',domain:'未归属业务域'}
  ],
  rules: [
   {id:'rule-1',name:'付款流水号完整性',code:'DEMO_REQUIRED',type:'完整性',severity:'中',datasetId:'orders',enabled:true,version:2,status:'已发布',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE record_id IS NULL',category:'项目编码',description:'只返回违规记录',owner:'示例维护人',dataLevel:'内部',frequencyCron:'',versions:[{version:2,status:'已发布',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE record_id IS NULL'},{version:1,status:'已归档',sql:'SELECT record_id FROM demo_lake.dwd_project_payment WHERE record_id IS NULL'}]},
   {id:'rule-2',name:'实际付款金额范围',code:'DEMO_RANGE',type:'有效性',severity:'高',datasetId:'orders',enabled:true,version:1,status:'草稿',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE amount < 0',category:'项目编码',description:'固定草稿示例',owner:'',dataLevel:'',frequencyCron:'',versions:[{version:1,status:'草稿',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE amount < 0'}]},
   {id:'rule-3',name:'示例未绑定规则',code:'DEMO_UNBOUND',type:'唯一性',severity:'低',datasetId:'',enabled:false,version:1,status:'已发布',sql:'',category:'',description:'未绑定资产，不能执行',owner:'',dataLevel:'',frequencyCron:'',versions:[{version:1,status:'已发布',sql:''}]}
  ],
  templates:[
   {id:'template-1',name:'示例非空检查',code:'DEMO_NOT_NULL',category:'完整性',severityDefault:'中',actionDefault:'告警',description:'检查指定字段是否为空',sqlTemplate:'SELECT * FROM {{table}} WHERE {{column}} IS NULL',paramSchema:'[{"name":"column","required":true}]',builtin:true},
   {id:'template-2',name:'示例自定义检查',code:'DEMO_CUSTOM',category:'CUSTOM',severityDefault:'中',actionDefault:'告警',description:'仅用于评审自定义模板的维护流程',sqlTemplate:'SELECT * FROM {{table}} WHERE {{column}} < 0',paramSchema:'[{"name":"column","required":true}]',builtin:false}
  ],
  monitors:[{id:'monitor-1',name:'示例周期验证',datasetId:'orders',ruleId:'rule-1',intervalMinutes:60,maxRetryAttempts:1,retryBackoffSeconds:0,ownerDept:'示例责任部门',enabled:true,lastTriggeredAt:'2026-11-11T08:00:00'}],
  workflows:[
   {id:'workflow-1',datasetId:'orders',taskId:'monitor-1',ruleId:'rule-1',version:2,binding:'demo-binding-orders',state:'未通过',trigger:'周期执行',attempt:1,maxRetry:1,completed:1,expected:1,start:'2026-11-11 08:00',end:'2026-11-11 08:01',runs:['run-1']},
   {id:'workflow-2',datasetId:'orders',taskId:'monitor-1',ruleId:'rule-1',version:2,binding:'demo-binding-orders',state:'运行中',trigger:'人工验证',attempt:1,maxRetry:0,completed:0,expected:1,start:'2026-11-11 09:00',end:'未结束',runs:['run-2']},
   {id:'workflow-3',datasetId:'orders',taskId:'monitor-1',ruleId:'rule-1',version:2,binding:'demo-binding-orders',state:'被阻断',trigger:'人工验证',attempt:2,maxRetry:1,completed:0,expected:1,start:'2026-11-11 07:00',end:'2026-11-11 07:00',runs:[]}
  ],
  runs:[
   {id:'run-1',jobId:'workflow-1',ruleId:'rule-1',version:2,datasetId:'orders',state:'未通过',quality:'发现违规数据',execution:'正常完成',statistics:'EXACT',total:100,failed:2,occurrences:2,sample:true,message:'固定示例：record_id存在空值',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE record_id IS NULL'},
   {id:'run-2',jobId:'workflow-2',ruleId:'rule-1',version:2,datasetId:'orders',state:'运行中',quality:'暂无有效结论',execution:'执行未完成',statistics:'UNAVAILABLE',total:null,failed:null,sample:false,message:'等待结果，不能视为通过',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE record_id IS NULL'},
   {id:'run-3',jobId:'',ruleId:'rule-1',version:1,datasetId:'orders',state:'执行失败',quality:'暂无有效结论',execution:'执行未完成',statistics:'UNAVAILABLE',total:null,failed:null,sample:false,message:'固定示例：连接读取失败，请核对连接状态与权限',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE record_id IS NULL'},
   {id:'run-4',jobId:'',ruleId:'rule-1',version:1,datasetId:'orders',state:'未通过',quality:'发现违规数据',execution:'正常完成',statistics:'UNDEDUPLICATED',total:100,failed:null,occurrences:4,sample:false,message:'多语句违规次数可能重复；精确统计不可用',sql:'SELECT * FROM demo_lake.dwd_project_payment WHERE record_id IS NULL; SELECT * FROM demo_lake.dwd_project_payment WHERE amount < 0'}
  ],
  issues:{}
 };
}());

window.DTS_SESSION.attach('quality',window.DTS_QUALITY_DATA);
