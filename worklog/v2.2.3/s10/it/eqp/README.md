# 独立设备领域 EQP

设备任务、层级、标准节点、付款及汇总分析构成独立设备领域，与项目管理模型没有 ref()/source() 依赖。`ods_eqp_project_info` 是设备任务基础信息；字段中的设备/任务编号不关联项目管理主数据。

- [模型及交付说明](models/README.md)
- [独立规划映射](planning/asset-map.json)：建议数据域 EQP、集市 EQP_MART、主题 EQP_TRACKING / EQP_PAYMENT；均为包外建议，不强制写入 dbt。
- [当前设备模型 ZIP](models/eqp-dbt-model-20261020-r2-integrated.zip) / [当前模型源码](models/current/)。
- [当前设备大屏](screens/gpmc-eqp-tracking-20261018.json) / [大屏交付说明](screens/README.md)。
- [测试数据当前入口](testdata/README.md) 已按独立设备业务提供；[历史设备数据目录](../pjm/testdata/eqp/) 继续兼容，[历史兼容大屏路径](../pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json) 保留同一内容，以保持来源校验和已有工具链接。业务归属已独立为 EQP。

## 当前设备大屏

[设备采购大屏 JSON](screens/gpmc-eqp-tracking-20261018.json) 已同步 2026-10-17 层级甘特修复：

- 按 `parent_device_no → device_no` 建树，以设备编号区分同名设备，支持多级展开/收起与全部展开/收起。
- 保留“一、（一）、1、4.1、4.1.1”等客户序号；优先采用原表有效行号，缺失时按序号自然排序。
- 无节点计划的父级设备仍显示；按一级设备、责任单位或健康状态筛选时保留命中设备的祖先。
- 点击设备查看标准节点计划和实际进度，展示设备信息、责任单位/责任人及后墙时间。

设备模式通过 `hierarchyMode: equipment` 启用，复用原甘特时间轴和明细。当前模板需具备设备模式支持的前端；首次修复为 `c01b0c4aa`，历史已验收构建为 `287e2833b`。模板中的 12 处数据库绑定仍为 `{{DATABASE_ID}}`，使用时选择实际设备数据源；模板不携带现场数据库或大屏 ID。

详细规则与截图见 [大屏说明](../pjm/screens/README.md#2026-10-17-设备层级甘特)，正式包身份、校验和、现场待办及分阶段验证状态见 [验证记录](../pjm/screens/evidence/eqp-gantt-tree-20261017/release-verification.json)。源码、隔离 SQL 检查通过；前端已完成直接部署，真实数仓的 20 台设备及五级层级、节点明细在 Chromium 95 桌面和窄屏下验收通过，见 [部署验收记录](../pjm/screens/evidence/eqp-gantt-deployed-20261017/deployment-verification.json)。

## 2026-10-23 测试数据直接入口

设备 Excel、CSV、客户原始工作簿、空模板和离线节点转换工具已完整复制到 [testdata/](testdata/README.md)。旧 pjm/testdata/eqp/ 继续保留为历史兼容路径，逐字节一致；当前使用无需再到项目管理目录查找。17 节点一体化模型 ZIP 和当前大屏均未改写，校验见 ../content-index.json。
