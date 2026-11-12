(function(){'use strict';window.DTS_SECURITY_DATA={
 requests:[{id:'req-1',name:'示例订单明细',dataset:'orders',requester:'示例数据管理员',target:'示例使用人',permissions:['查询','预览'],state:'待审批',from:'2026-11-11',to:'2026-11-18',reason:'固定评审用途',current:true,step:1},{id:'req-2',name:'示例供应商',dataset:'supplier',requester:'示例其他管理员',target:'示例使用人',permissions:['预览'],state:'已通过',from:'2026-11-01',to:'2026-11-08',reason:'历史申请固定示例',current:false,step:2}],
 mappings:[{id:'mapping-1',source:'示例业务系统',sourceLevel:'INTERNAL',platformLevel:'内部'},{id:'mapping-2',source:'示例业务系统',sourceLevel:'SECRET',platformLevel:'秘密'}],
 masking:[{id:'mask-1',dataset:'orders',column:'phone',func:'PARTIAL',args:'',global:false}],
 sensitiveFields:[{name:'phone',category:'联系电话',reason:'字段名称匹配',func:'PARTIAL'},{name:'customer_name',category:'个人姓名',reason:'字段名称匹配',func:'PARTIAL'},{name:'api_key',category:'认证凭据',reason:'字段名称匹配',func:'REDACT'}],
 grants:[{id:'grant-1',assetType:'数据表',assetId:'orders',granteeType:'用户',grantee:'示例使用人',permission:'查看',to:'2026-11-18',by:'示例数据管理员',reason:'固定授权示例',state:'有效'}],
 audits:[{id:'audit-1',time:'2026-11-11T08:00',action:'权限校验拒绝',asset:'示例供应商',target:'示例使用人',permission:'查询',operator:'示例使用人',oa:'DEMO-OA-001',detail:'固定示例：当前范围未授权，不代表真实审计记录。'}],
 actions:[['CREATE','新增'],['DELETE','删除'],['UPDATE','修改'],['COPY','复制'],['IMPORT','导入'],['EXPORT','导出'],['ARCHIVE','归档'],['DESTROY','销毁']]
};}());
