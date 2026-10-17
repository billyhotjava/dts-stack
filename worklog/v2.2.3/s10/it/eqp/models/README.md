# EQP 设备一体化模型包

正式交付：`eqp-dbt-model-20261017-integrated.zip`，独立 dbt 项目 `eqp_analytics_v1`，17 个 SQL 节点、14 个可导入模型。

| 分层 | 数量 | 内容 |
|---|---:|---|
| SOURCE/ODS | 3 | ods_eqp_project_info、ods_eqp_node_plan_import、ods_eqp_payment_plan |
| 技术 STG | 3 | 设备基础信息、节点、付款的类型清洗 |
| 维度 | 2 | 标准节点、节点状态 |
| 明细 | 3 | 设备任务、设备节点、设备付款 |
| 汇总 | 4 | 设备月度、节点进度、付款月度、任务逐级汇总 |
| 应用 | 2 | 设备跟踪看板、设备 KPI |

三张 ODS 名称、字段及数据类型沿用原基线；设备金额逐级汇总和节点状态规则不变。16 个指标仍保留历史 pjm_eqp_* 编码，避免破坏现有指标引用，当前归属以 EQP 项目及包外规划为准。

模型不嵌入数据域/集市/过程/主题或现场 ID。目标 schema 由运行 profile 选择，草稿导入不自动发布、建表或接入测试数据。

从仓库根目录通过既有 `worklog/v2.2.3/s10/it/pjm/models/build_integrated_package.py --domain all` 正式构建两包。输出为 `builds/offline/model-packages/eqp-separation-20261017/`，含 SHA256、实际 dbt 构建、模型边界及设备业务对账证据。ZIP 内含完整模型源码、宏、测试、manifest、catalog 和本包指标表。

已有旧项目下的设备节点不自动删除；变更 unique_id 的存量迁移与物理表复用应先预览，避免重复导入后在相同 schema 争用同名表。
