(function () {
 'use strict';
 window.DTS_WORKBENCH_DATA={components:[
 {key:'leader-kpi',title:'概览指标',description:'查看平台核心指标和使用趋势',leader:true},
 {key:'top-reports',title:'常用大屏',description:'快速访问常用报表和大屏',leader:true},
 {key:'core-assets',title:'核心资产',description:'查看重点数据资产入口',leader:true},
 {key:'screen-strip',title:'已发布大屏',description:'查看已发布的大屏成果',leader:true},
 {key:'todo',title:'待办事项',description:'处理审批、阻断和异常任务',action:'查看待办',url:'governance-native.html?view=workbench-todo'},
 {key:'bi-delivery',title:'BI 与大屏成果',description:'查看 BI 看板、大屏和分析成果',action:'查看成果',url:'governance-native.html?view=bi-dashboards'},
 {key:'data-sources',title:'数据源接入',description:'配置和查看数据源接入状态',action:'配置数据源',url:'sources.html'},
 {key:'first-report',title:'首张报表',description:'接入一张业务表并生成报表',action:'开始首单',url:'governance-native.html?view=workbench-home&section=data-management&journey=first-report'},
 {key:'golden-chain',title:'数据交付链路',description:'查看数据从接入到消费的交付链路',action:'查看链路',url:'modeling-native.html?view=home-workspace'},
 {key:'governance-blockers',title:'治理阻断',description:'查看质量、权限和发布检查阻断',action:'处理阻断',url:'governance-native.html?view=quality-run-records'},
 {key:'api-services',title:'数据 API 服务',description:'查看和发布数据 API 服务',action:'发布 API',url:'governance-native.html?view=service-api'},
 {key:'ops-health',title:'运行健康',description:'查看调度、运行和异常状态',action:'查看运行',url:'development-native.html?view=overview'}],
 todos:[{id:'todo-1',type:'ACCESS_APPROVAL',title:'示例资产访问申请',message:'固定待审批样例',status:'待审批',createdAt:'2026-11-01 09:00',url:'governance-native.html?view=access',action:'前往审批'},
 {id:'todo-2',type:'QUALITY',title:'示例质量问题',message:'固定质量核查样例',status:'待处理',createdAt:'2026-11-02 10:00',url:'governance-native.html?view=quality-rule-list',action:'查看质量'},
 {id:'todo-3',type:'SCHEMA_DRIFT',title:'示例字段结构变化',message:'固定结构变化提醒',status:'待确认',createdAt:'2026-11-03 11:00',url:'governance-native.html?view=assets',action:'查看详情'}],
 stages:[
 {key:'planning',title:'数仓规划',owner:'数据架构师',result:'确认数据应该落到哪个业务主题',evidence:'主题域、业务过程、资产归属',param:'domainId',requires:[],url:'planning.html?view=business-domains',action:'确认数仓规划',support:'governance-native.html?view=metadata',supportAction:'核对资产目录'},
 {key:'standards',title:'数据标准',owner:'数据管家',result:'让字段命名、类型和口径可复用',evidence:'数据元、码表、落标覆盖率',param:'standardDraftId',requires:[],url:'modeling-native.html?view=standards-fields',action:'维护数据元',support:'modeling-native.html?view=standards-codes',supportAction:'维护码表'},
 {key:'integration',title:'数据集成',owner:'数据工程师',result:'拿到可运行的数据链路',evidence:'连接测试、字段探测、同步预检',param:'sourceId',requires:[],url:'sources.html',action:'配置数据源',support:'sources.html',supportAction:'生成同步任务'},
 {key:'modeling',title:'维度建模',owner:'建模工程师',result:'形成事实、维度和汇总模型',evidence:'模型字段、血缘、校验结果',param:'modelSpecId',requires:['standardDraftId'],url:'modeling-native.html?view=dimensions-workbench',action:'进入模型工作台',support:'modeling-native.html?view=dimensions-workbench&tab=implementation',supportAction:'高级建模'},
 {key:'metrics',title:'数据指标',owner:'业务分析师',result:'把业务问题沉淀为指标资产',evidence:'指标口径、计算逻辑、责任人',param:'metricId',requires:['modelSpecId'],url:'modeling-native.html?view=metrics-atomic',action:'设计指标',support:'modeling-native.html?view=home-workspace',supportAction:'查看建模概览'},
 {key:'development',title:'数据开发',owner:'数据开发工程师',result:'让数据产品能按调度稳定产出',evidence:'任务配置、运行日志、补数记录',param:'runId',requires:['modelSpecId'],url:'development-native.html?view=scripts',action:'开发数据任务',support:'development-native.html?view=instances&entryKey=AIRFLOW_DAG',supportAction:'查看运行实例'},
 {key:'service',title:'数据服务',owner:'服务发布人',result:'交付业务可用的数据消费入口',evidence:'API、报表、授权记录',param:'serviceId',requires:['modelSpecId'],url:'governance-native.html?view=service-api',action:'发布数据 API',support:'governance-native.html?view=bi-dashboards',supportAction:'创建报表'},
 {key:'evidence',title:'运行证据',owner:'运维与数据管家',result:'证明链路持续可用',evidence:'实例、告警、质量检查、服务日志',param:'auditId',requires:['serviceId'],url:'development-native.html?view=instances',action:'查看运行证据',support:'development-native.html?view=overview',supportAction:'运行概览'}],
 evidence:[['sourceId','来源','sources.html'],['standardDraftId','标准','modeling-native.html?view=standards-fields'],['modelSpecId','模型','modeling-native.html?view=dimensions-workbench'],['metricId','指标','modeling-native.html?view=metrics-atomic'],['serviceId','服务','governance-native.html?view=service-api'],['runId','质量','governance-native.html?view=quality-run-records'],['serviceId','权限','governance-native.html?view=grant-management'],['runId','运行','development-native.html?view=instances'],['auditId','审计','development-native.html?view=evidence']],
 contextLabels:{sourceId:'数据源',planId:'建设计划',domainId:'主题域',standardDraftId:'标准草稿',modelSpecId:'模型',revision:'模型版本',modelType:'模型类型',metricId:'指标',serviceId:'服务',runId:'运行',auditId:'审计'}
 };
}());
