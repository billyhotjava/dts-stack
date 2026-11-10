(function () {
 'use strict';
 window.DTS_SERVICES_DATA={
  apis:[{id:'api-1',name:'示例明细查询',code:'DEMO_QUERY',method:'GET',path:'/demo/data',classification:'内部',datasetId:'orders',qpsLimit:10,dailyLimit:1000,description:'固定评审示例',status:'草稿',recentCalls:null}],
  catalogProducts:[{id:'catalog-product-1',name:'示例数据产品',code:'DEMO_DATA_PRODUCT',ownerDept:'示例责任部门',description:'固定资产与指标打包示例',status:'草稿',classification:'内部',freshnessSla:'24h',lifecycleStatus:'建设中',visibility:'仅负责人',consumerEntry:'',datasetIds:['orders'],indicatorCodes:['DEMO_COUNT']},{id:'catalog-product-2',name:'示例待补齐产品',code:'DEMO_INCOMPLETE',ownerDept:'',description:'显示发布前需补充的内容',status:'草稿',classification:'',freshnessSla:'',lifecycleStatus:'建设中',visibility:'仅负责人',consumerEntry:'',datasetIds:[],indicatorCodes:[]}],
  products:[{id:'service-product-1',name:'示例服务数据产品',code:'DEMO_SERVICE_PRODUCT',productType:'示例类型',status:'草稿',sla:'24h',refreshFrequency:'每日',description:'数据推送菜单当前复用的数据产品页面固定示例',datasets:['orders'],currentVersion:'v1',versions:[{version:'v1',status:'草稿',diffSummary:'固定初始版本',fields:[],consumption:{},metadata:{}}]}],
  tokens:[{id:'token-1',hint:'DEMO_…_ONLY',scope:'当前用户',createdAt:'2026-11-11 08:00',expiresAt:'固定示例，未指定',revoked:false}]
 };
}());
