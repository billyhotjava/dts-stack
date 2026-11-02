# 独立设备领域 EQP

设备任务、层级、标准节点、付款、风险及汇总分析构成独立设备领域，与项目管理模型没有 ref()/source() 依赖。`ods_eqp_project_info` 是设备任务基础信息；字段中的设备/任务编号不关联项目管理主数据。设备风险台账 `ods_eqp_risk`（S10DC-191）的项目编号就是设备编号。

- [模型](../../03-modeling/eqp/README.md)：[eqp-dbt-model-20261026-integrated.zip](../../06-delivery/packages/eqp/eqp-dbt-model-20261026-integrated.zip)，[当前源码](../../03-modeling/eqp/dbt/README.md)；风险模型的可编辑源码在 [models/risk/](../../03-modeling/eqp/extensions/risk/README.md)。
- [测试数据](../../02-ingestion/eqp/README.md)：Excel、CSV、客户原始工作簿、空模板和离线节点转换工具；风险台账由 testdata/build_risk_xlsx.py 生成。
- [大屏](../../05-applications/eqp/README.md)：[设备跟踪 gpmc-eqp-tracking-20261026-r3.json](../../05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json)、[设备风险 gpmc-eqp-risk-20261026.json](../../05-applications/eqp/current/gpmc-eqp-risk-20261026.json)。
- [规划映射](asset-map.json)：建议数据域 EQP、集市 EQP_MART、主题 EQP_TRACKING / EQP_PAYMENT，均为包外建议，不写入 dbt。

`../pjm/testdata/eqp/` 和 `../pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json` 是历史兼容路径，内容与本目录逐字节一致，由 `manage.py check` 和前端测试 `EquipmentGantt.source-contract.test.ts` 读取，不表示设备归属项目管理。风险台账同样在 `../pjm/testdata/eqp/` 有一份，ODS 结构生成和包构建读那里；风险大屏只在本目录。
