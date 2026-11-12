(function () {
 'use strict';
 var checksum='7d8e12d1f3a47c6e02b9283104af06dcd8a55f90271e3a9648e0b193c24d7f15';
 var datasets=[{id:'bi-summary',name:'项目资金执行数据集',version:1,checksum:checksum,contractVersion:'1.0',layer:'DWS',classification:'DATA_INTERNAL',ownerDept:'项目管理部',ownerDeptCode:'DEMO_DEPT',domain:'项目资金域',refresh:'每日',semanticModels:['项目付款汇总模型'],description:'已发布且治理就绪的固定评审样例',dimensions:[{code:'category_code',label:'项目编码',type:'VARCHAR',filterOps:['EQ','NE','IN','NOT_IN','IS_NULL','IS_NOT_NULL']},{code:'record_date',label:'统计截止日期',type:'DATE',filterOps:['EQ','GTE','LTE','BETWEEN'],timeGrains:['DAY','WEEK','MONTH','YEAR']}],metrics:[{code:'record_count',label:'付款笔数'},{code:'total_value',label:'实际付款金额'}]},
 {id:'bi-application',name:'示例应用数据集',version:2,checksum:'6c6d302e03a58db831f68acd9976bdd6c3e831ff7f76a5b98f20e7f252a7db02',contractVersion:'1.0',layer:'ADS',classification:'DATA_SECRET',ownerDept:'项目管理部',ownerDeptCode:'DEMO_DEPT',domain:'项目资金域',refresh:'每日',semanticModels:['示例应用模型'],description:'第二个固定发布版本',dimensions:[{code:'category_code',label:'项目编码',type:'VARCHAR',filterOps:['EQ','IN']}],metrics:[{code:'record_count',label:'付款笔数'}]}];
 function spec(){return {apiVersion:'dts.analysis/v1',dataset:{id:'bi-summary',version:1,contractVersion:'1.0',checksum:checksum},dimensions:[{field:'category_code',alias:null}],metrics:[{code:'record_count',alias:null}],derivedMetrics:[],filters:[],timeRange:null,orderBy:[],limit:5000,visualization:{type:'bar',settings:{'graph.dimensions':['category_code'],'graph.metrics':['record_count']}}};}
 var published=spec();
 window.DTS_BI_DATA={datasets:datasets,analyses:[
 {id:'analysis-1',name:'项目付款笔数分析',description:'固定已发布分析',status:'已发布',version:1,publishedRevision:101,permissions:{write:true,publish:true,export:true},spec:published,versions:[{revision:101,version:1,status:'已发布',checksum:checksum,spec:JSON.parse(JSON.stringify(published))}]},
 {id:'analysis-2',name:'示例草稿分析',description:'待维护的固定草稿',status:'草稿',version:1,publishedRevision:null,permissions:{write:true,publish:true,export:false},spec:spec(),versions:[]},
 {id:'analysis-3',name:'示例只读分析',description:'无维护或导出权限的固定示例',status:'已发布',version:1,publishedRevision:103,permissions:{write:false,publish:false,export:false},spec:spec(),versions:[{revision:103,version:1,status:'已发布',checksum:checksum,spec:spec()}]},
 {id:'analysis-4',name:'示例归档分析',description:'历史发布版本保留',status:'已归档',version:1,publishedRevision:104,permissions:{write:true,publish:false,export:false},spec:spec(),versions:[{revision:104,version:1,status:'已发布',checksum:checksum,spec:spec()}]}
 ],rows:window.DTS_PROJECT_BUDGET.projects.map(function(project){return [project.code,project.paymentCount];}),departments:[['DEMO_DEPT','项目管理部']],roles:[['BI_ANALYST','示例分析角色']]};
}());
