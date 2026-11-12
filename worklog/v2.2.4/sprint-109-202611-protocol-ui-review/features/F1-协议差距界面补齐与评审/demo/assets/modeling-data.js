window.DTS_MODELING_DATA={
  standards:{
    fields:[{id:'field-id',code:'record_id',name:'付款流水号',dataType:'BIGINT',length:'—',definition:'财务系统付款流水唯一标识',domain:'项目资金域',source:'项目财务台账库',security:'内部',version:1,state:'有效',references:1,nullable:false,isPk:true},{id:'field-amount',code:'amount',name:'实际付款金额',dataType:'DECIMAL',length:'18',precision:'18',scale:'2',definition:'实际付款金额，保留两位小数',domain:'项目资金域',source:'项目财务台账库',security:'内部',version:1,state:'有效',references:0,nullable:true}],
    codes:[{id:'code-status',code:'DEMO_STATUS',name:'示例状态代码集',dataType:'STRING',domain:'项目资金域',scope:'示例模型',definition:'示例业务记录状态',version:1,state:'已发布',count:2,values:[['DRAFT','草稿'],['CONFIRMED','已确认']]}],
    roots:[{id:'root-id',code:'record',name:'示例记录',definition:'record',scope:'rec',domain:'项目编码',version:1,state:'有效'}],
    dictionary:[{id:'dict-id',code:'demo_record',name:'示例记录',definition:'本地评审用记录',scope:'record',domain:'项目编码',version:1,state:'有效'}],
    mappings:[{id:'mapping-id',code:'record_id',name:'付款流水号',standard:'付款流水号',modelId:'model-draft',model:'项目付款明细',dataType:'BIGINT',version:1,state:'草稿'},{id:'mapping-published',code:'amount',name:'实际付款金额',standard:'实际付款金额',modelId:'model-published',model:'项目付款汇总',dataType:'DECIMAL',version:1,state:'已发布'}]
  },
  models:[
    {id:'model-draft',code:'dwd_project_payment',name:'项目付款明细',type:'明细表',layer:'DWD',domain:'项目资金域',category:'项目与财务管理',department:'项目管理部',state:'草稿',revision:1,description:'按付款流水号保留一行；关联项目与合同，金额为人民币实际付款；静态示例刷新后恢复',fields:[{name:'record_id',label:'付款流水号',type:'BIGINT',pk:true,nullable:false,standard:'付款流水号 v1'},{name:'amount',label:'实际付款金额',type:'DECIMAL',pk:false,nullable:true,standard:'实际付款金额 v1'},{name:'project_code',label:'项目编码',type:'STRING',pk:false,nullable:false,standard:'—'},{name:'contract_code',label:'合同编码',type:'STRING',pk:false,nullable:false,standard:'—'},{name:'record_date',label:'付款日期',type:'DATE',pk:false,nullable:false,standard:'—'}],build:'尚未构建',release:'尚未发布',saved:true},
    {id:'model-published',code:'dws_project_payment',name:'项目付款汇总',type:'汇总表',layer:'DWS',domain:'项目资金域',category:'项目与财务管理',department:'项目管理部',state:'已发布',revision:2,description:'固定状态示例，未构建真实表',fields:[{name:'total_amount',label:'累计实际付款金额',type:'DECIMAL',pk:false,nullable:true,standard:'实际付款金额 v1'}],build:'示例完成（无实物）',release:'示例 v1（无实物）',saved:true},
    {id:'dimension-demo',code:'dim_demo_category',name:'项目维度',type:'维度',layer:'—',domain:'项目资金域',category:'项目与财务管理',department:'项目管理部',state:'草稿',revision:1,description:'项目维度定义',fields:[{name:'category_code',label:'分类编码',type:'STRING',pk:true,nullable:false,standard:'—'}],build:'不适用',release:'未发布',saved:true},
    {id:'model-archived',code:'ads_demo_old',name:'示例归档应用表',type:'应用表',layer:'ADS',domain:'项目资金域',category:'项目与财务管理',department:'项目管理部',state:'已归档',revision:1,description:'只读归档状态示例',fields:[],build:'尚未构建',release:'尚未发布',saved:true}
  ],
  metrics:{atomic:[],derived:[],composite:[],modifiers:[],periods:[]},
  importHistory:[],metricHistory:[]
};
(function(d){
  [['atomic','原子指标'],['derived','派生指标'],['composite','复合指标'],['modifiers','修饰词'],['periods','时间周期']].forEach(function(pair){
    d.metrics[pair[0]]=[{id:pair[0]+'-draft',code:'demo_'+pair[0],name:'示例'+pair[1],definition:'用于本地界面评审的'+pair[1]+'定义',category:'项目与财务管理',domain:pair[0]==='composite'?'': '项目资金域',process:'示例业务过程',owner:'示例负责人',department:'项目管理部',state:'草稿',version:1,group:'demo.record',source:'model-draft',field:'amount',aggregation:'SUM',mode:pair[0]==='atomic'?'模型聚合':'公式计算',formula:'${demo_atomic@1}',upstream:'demo_atomic@1',unit:'元',scale:2,analysis:'时间趋势',timeField:'',dimensions:'',filters:'',threshold:'',saved:true},
      {id:pair[0]+'-published',code:'demo_'+pair[0]+'_published',name:'示例已发布'+pair[1],definition:'固定已发布状态示例；不代表真实发布',category:'项目与财务管理',domain:'项目资金域',process:'示例业务过程',owner:'示例负责人',department:'项目管理部',state:'已发布',version:1,group:'demo.record',source:'model-published',field:'total_amount',aggregation:'SUM',mode:'预计算',formula:'',upstream:'demo_atomic@1',unit:'元',scale:2,analysis:'时间趋势',saved:true}];
  });
}(window.DTS_MODELING_DATA));
