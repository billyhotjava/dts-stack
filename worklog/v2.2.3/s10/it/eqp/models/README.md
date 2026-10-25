# EQP 设备一体化模型包

- [eqp-dbt-model-20261020-r2-integrated.zip](eqp-dbt-model-20261020-r2-integrated.zip) / [SHA256](eqp-dbt-model-20261020-r2-integrated.zip.sha256)
- [当前源码](current/)：从 ZIP 按原字节展开，构建元数据留在 ZIP 的 target/ 内。
- [正式构建证据](eqp-integrated-build-evidence-20261020-r2.json)：源提交 `bee8dacaa1631fd81229114afa49a85be199e870`，真实 dbt parse/build/docs 及隔离数据库结果。

独立 dbt 项目 `eqp_analytics_v1`，17 个 SQL 节点、14 个可导入模型。

| 分层 | 数量 | 内容 |
|---|---:|---|
| SOURCE/ODS | 3 | ods_eqp_project_info、ods_eqp_node_plan_import、ods_eqp_payment_plan |
| 技术 STG | 3 | 设备基础信息、节点、付款的类型清洗 |
| 维度 | 2 | 标准节点、节点状态 |
| 明细 | 3 | 设备任务、设备节点、设备付款 |
| 汇总 | 4 | 设备月度、节点进度、付款月度、任务逐级汇总 |
| 应用 | 2 | 设备跟踪看板、设备 KPI |

- ODS 业务列名保持原值，原始业务字段为 varchar(500)，技术字段与文件接入程序一致，自动 id 为 bigint 自增主键。
- 16 个指标保留历史 `pjm_eqp_*` 编码，避免破坏现有引用，归属以 EQP 项目为准。
- 全部 dbt 数据质量测试为 WARN（对齐 06patch）。随包平台宏与平台逐字节一致，业务宏带业务前缀，不声明 dbt 依赖包。
- 模型不嵌入数据域/集市/过程/主题或现场 ID；草稿导入不自动发布、建表或接入测试数据。

正式构建：仓库根目录运行 `worklog/v2.2.3/s10/it/pjm/models/build_integrated_package.py --domain all --package-date YYYYMMDD`，再用 `../../deliver_model_packages.py` 登记。`current/` 和 ZIP 不手改。

`eqp-dbt-model-20261017/20261018/20261019-integrated.zip` 是平台 Java 测试（`ModelingIntegratedOdsBuildTest`、`DbtScopedProjectServiceTest`、`DbtPackageDependencyCheckTest`）和 `../../test_package_inventory_*.py` 的固定输入，不是当前交付，不要删除或导入。

已有旧项目下的设备节点不自动删除；变更 unique_id 的存量迁移与物理表复用应先预览，避免在相同 schema 争用同名表。
