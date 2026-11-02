# EQP 设备一体化模型包

- [eqp-dbt-model-20261026-integrated.zip](../../06-delivery/packages/eqp/eqp-dbt-model-20261026-integrated.zip) / [SHA256](../../06-delivery/packages/eqp/eqp-dbt-model-20261026-integrated.zip.sha256)
- [当前源码](dbt/README.md)：从 ZIP 按原字节展开，构建元数据留在 ZIP 的 target/ 内。
- [正式构建证据](../../06-delivery/packages/eqp/eqp-integrated-build-evidence-20261026.json)：源提交 `1c2d2f171942fecaedf8e2943e5c0bdd017c99ac`，真实 dbt parse/build/docs、隔离数据库结果和 675 项业务核对；平台离线包检查 19 个模型 0 错误。
- 风险模型的可编辑源码在 [risk/](extensions/risk/README.md)，正式构建时加进本包（S10DC-191）。

独立 dbt 项目 `eqp_analytics_v1`，23 个 SQL 节点、19 个可导入模型。

| 分层 | 数量 | 内容 |
|---|---:|---|
| SOURCE/ODS | 4 | ods_eqp_project_info、ods_eqp_node_plan_import、ods_eqp_payment_plan、ods_eqp_risk |
| 技术 STG | 4 | 设备基础信息、节点、付款、风险的类型清洗 |
| 维度 | 3 | 标准节点、节点状态、风险完成状态 |
| 明细 | 4 | 设备任务、设备节点、设备付款、设备风险 |
| 汇总 | 5 | 设备月度、节点进度、付款月度、任务逐级汇总、风险月度 |
| 应用 | 3 | 设备跟踪看板、设备 KPI、风险管控台账 |

- ODS 业务列名保持原值，原始业务字段为 varchar(500)，技术字段与文件接入程序一致，自动 id 为 bigint 自增主键。
- 16 个指标保留历史 `pjm_eqp_*` 编码，避免破坏现有引用，归属以 EQP 项目为准。
- 全部 dbt 数据质量测试为 WARN（对齐 06patch）。随包平台宏与平台逐字节一致，业务宏带业务前缀，不声明 dbt 依赖包。
- 模型不嵌入数据域/集市/过程/主题或现场 ID；草稿导入不自动发布、建表或接入测试数据。

正式构建：先用 `../../ods_package.py build --package pjm` 生成 ODS 结构包并提交，在同一提交上运行接入程序的 FileOdsContractTest，再在仓库根目录运行 `worklog/v2.2.3/s10/_tools/datagovernance/generators/pjm/build_integrated_package.py --domain eqp --package-date YYYYMMDD`，最后用 `../../deliver_model_packages.py --domain eqp` 登记。`current/` 和 ZIP 不手改。

上一版 `eqp-dbt-model-20261020-r2-integrated.zip`（17 个节点，没有风险模型）被 `ModelArchiveDeliveredPackagesTest` 按哈希引用，保留但不再导入。`eqp-dbt-model-20261017/20261018/20261019-integrated.zip` 是平台 Java 测试（`ModelingIntegratedOdsBuildTest`、`DbtScopedProjectServiceTest`、`DbtPackageDependencyCheckTest`）和 `../../test_package_inventory_*.py` 的固定输入，不是当前交付，不要删除或导入。

已有旧项目下的设备节点不自动删除；变更 unique_id 的存量迁移与物理表复用应先预览，避免在相同 schema 争用同名表。
