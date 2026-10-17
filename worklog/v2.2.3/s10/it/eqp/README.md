# 独立设备领域 EQP

设备任务、层级、标准节点、付款及汇总分析构成独立设备领域，与项目管理模型没有 ref()/source() 依赖。`ods_eqp_project_info` 是设备任务基础信息；字段中的设备/任务编号不关联项目管理主数据。

- [模型及交付说明](models/README.md)
- [独立规划映射](planning/asset-map.json)：建议数据域 EQP、集市 EQP_MART、主题 EQP_TRACKING / EQP_PAYMENT；均为包外建议，不强制写入 dbt。
- 测试数据仍在 [历史设备数据目录](../pjm/testdata/eqp/)，大屏仍在 [历史设备大屏](../pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json)，以保留来源校验和已有工具链接。它们的业务归属已独立为 EQP。
