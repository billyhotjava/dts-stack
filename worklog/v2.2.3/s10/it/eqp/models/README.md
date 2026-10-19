# EQP 设备一体化模型包

## 当前文件入口

- [正式模型 ZIP](eqp-dbt-model-20261020-r2-integrated.zip) / [SHA256](eqp-dbt-model-20261020-r2-integrated.zip.sha256)。
- [当前源码](current/)：从上述 ZIP 按原字节展开，含模型 SQL/YAML、宏、测试及包声明；构建元数据在 ZIP 的 target/ 内。
- [正式构建证据](eqp-integrated-build-evidence-20261020-r2.json)：源提交 `bee8dacaa1631fd81229114afa49a85be199e870`，真实 dbt parse/build/docs 及隔离数据库结果。

`current/` 是已构建交付物的源码快照，供查阅与比对。后续修复仍进入既有构建入口及其来源，提交后重新正式构建并同步 ZIP、快照和 `../../delivery-manifest.json`；不手工改快照或原 ZIP。当前交付不包含现场模型迁移或大屏发布。

正式交付：`eqp-dbt-model-20261020-r2-integrated.zip`，独立 dbt 项目 `eqp_analytics_v1`，17 个 SQL 节点、14 个可导入模型。

| 分层 | 数量 | 内容 |
|---|---:|---|
| SOURCE/ODS | 3 | ods_eqp_project_info、ods_eqp_node_plan_import、ods_eqp_payment_plan |
| 技术 STG | 3 | 设备基础信息、节点、付款的类型清洗 |
| 维度 | 2 | 标准节点、节点状态 |
| 明细 | 3 | 设备任务、设备节点、设备付款 |
| 汇总 | 4 | 设备月度、节点进度、付款月度、任务逐级汇总 |
| 应用 | 2 | 设备跟踪看板、设备 KPI |

三张 ODS 的业务列名保持原值，原始业务字段使用 varchar(500)，技术字段与文件接入程序一致，自动 id 为 bigint 自增主键；设备金额逐级汇总和节点状态规则不变。16 个指标仍保留历史 pjm_eqp_* 编码，避免破坏现有指标引用，当前归属以 EQP 项目及包外规划为准。

模型不嵌入数据域/集市/过程/主题或现场 ID。目标 schema 由运行 profile 选择，草稿导入不自动发布、建表或接入测试数据。

从仓库根目录通过既有 `worklog/v2.2.3/s10/it/pjm/models/build_integrated_package.py --domain all` 正式构建两包（`--package-date YYYYMMDD`）。2026-10-20 一轮输出为 `builds/offline/model-packages/macro-ownership-20261020/`，含 SHA256、实际 dbt 构建、模型边界及设备业务对账证据。ZIP 内含完整模型源码、宏、测试、manifest、catalog 和本包指标表。

已有旧项目下的设备节点不自动删除；变更 unique_id 的存量迁移与物理表复用应先预览，避免重复导入后在相同 schema 争用同名表。

2026-10-20 r2：全部 dbt 数据质量测试统一为 WARN（对齐 06patch），模型 SQL 与宏不变，见 [降级记录](../../quality-warn-20261020/README.md)。

2026-10-20 按 dbt 运行时重构复核：去掉未被任何模型调用、且与平台运行时同名的 `macros/parse_date_safe.sql`，其余文件不变；随包平台宏与平台逐字节一致，不声明 dbt 依赖包。见 [复核记录](../../macro-ownership-20261020/README.md)。

2026-10-18 已按真实 JDBC 和 Addax 建表结果重新生成，先接入样例再构建及重复构建均通过；完整步骤见 [空库回归说明](../../ods-alignment-20261018/MANUAL-TEST.md)。现场仍需部署修复后的程序镜像。
