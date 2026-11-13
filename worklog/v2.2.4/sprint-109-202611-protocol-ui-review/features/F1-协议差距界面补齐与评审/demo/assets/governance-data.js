(function(){'use strict';window.DTS_GOVERNANCE_DATA={
 assets:[
 {id:'orders',name:'项目付款明细',family:'数据表',key:'demo.pg.public.dwd_project_payment',type:'PostgreSQL',source:'项目财务台账库',domain:'经营域',layer:'DWD',level:'内部',owner:'示例维护人',department:'项目管理部',description:'固定项目付款明细，仅用于界面评审。',governance:'已就绪',match:'已映射',eligible:'可消费',serving:'已同步',quality:'暂无证据',lifecycle:'在用',tags:['示例经营数据'],sealed:true},
 {id:'supplier',name:'示例供应商',family:'数据表',key:'demo.pg.public.supplier',type:'PostgreSQL',source:'项目财务台账库',domain:'采购域',layer:'ODS',level:'秘密',owner:'',department:'项目管理部',description:'',governance:'待补齐',match:'已映射',eligible:'有条件',serving:'不适用',quality:'未通过',lifecycle:'在用',tags:[],sealed:true},
 {id:'intake',name:'示例新采集表',family:'数据表',key:'demo.pg.public.intake',type:'PostgreSQL',source:'项目财务台账库',domain:'',layer:'ODS',level:'',owner:'',department:'',description:'等待定级和归属部门。',governance:'待补齐',match:'未映射',eligible:'不可消费',serving:'不适用',quality:'暂无证据',lifecycle:'待治理',tags:[],sealed:false},
 {id:'model',name:'项目付款汇总模型',family:'数据模型',key:'demo.model.dws_project_payment',type:'不适用',source:'建模工作台',domain:'经营域',layer:'DWS',level:'内部',owner:'示例维护人',department:'项目管理部',description:'模型资产详情保留来源和关联关系。',governance:'已就绪',match:'已映射',eligible:'可消费',serving:'已同步',quality:'暂无证据',lifecycle:'在用',tags:['示例经营数据']}
 ],
 fields:[['record_id','记录标识','BIGINT','不允许','付款流水号 v1'],['amount','金额','DECIMAL(18,2)','允许','实际付款金额 v1'],['record_date','记录日期','DATE','不允许','未绑定']],
 categories:[{id:'builtin',code:'DEMO_BUSINESS',name:'项目与财务管理',parent:'',description:'固定的预置示例，代表预置项维护限制。',enabled:true,builtin:true,sort:'0'},{id:'custom',code:'DEMO_CUSTOM',name:'示例自定义分类',parent:'',description:'用于演示客户自定义分类维护。',enabled:true,builtin:false,sort:'1'}],
 tags:[{id:'tag-1',category:'builtin',code:'DEMO_OPERATION',name:'示例经营数据',color:'#1677ff',description:'业务语义标签，不承载密级。',enabled:true,builtin:true},{id:'tag-2',category:'custom',code:'DEMO_ORDER',name:'示例订单',color:'#52c41a',description:'自定义标签示例。',enabled:true,builtin:false}],
 packageFiles:[['01-business-terms.csv','业务术语'],['02-data-elements.csv','数据元'],['03-reference-code-directories.csv','码表目录'],['04-reference-code-items.csv','码表码值'],['05-reference-code-mappings.csv','码表映射'],['06-measurement-units.csv','计量单位']],
 packageRuns:[{id:'fixed-applied',name:'固定标准包示例',source:'上传',state:'已应用',summary:'示例新增6条；非真实导入',actor:'示例维护人',time:'固定示例'}]
};}());

window.DTS_SESSION.attach('governance',window.DTS_GOVERNANCE_DATA);
