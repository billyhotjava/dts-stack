# 独立设备领域 EQP 一体化模型包

包含 23 个 SQL 节点、19 个可导入模型和 4 张 SOURCE/ODS 结构表。dbt 项目为 `eqp_analytics_v1`；没有外部 source() 或跨业务包 ref()，可独立导入和构建。

设备属于独立业务领域，设备编号和任务层级不关联项目管理主数据；ods_eqp_* 表名及业务字段与平台接入一致，设备风险台账 ods_eqp_risk 的项目编号即设备编号（S10DC-191）。dbt 模型不写数据域、数据集市、过程、主题等目标归属；按目标环境可选配置，发布密级由操作者显式确认。

业务 SQL 计算口径和稳定指标编码沿用已核验基线。ODS 字段与平台文件接入生成的结构一致；启用自动 ID，来源文件、批次及执行信息由接入任务写入。推荐先通过页面接入 Excel，再导入本包并构建。包内 file-ods-contract.json 记录真实程序 DDL 与校验来源。ODS 首次构建创建空表，后续构建只核验兼容结构并保留已接入的数据。测试数据用于隔离 PostgreSQL 验证，不会自动写入客户环境。

数据质量检查：全部 dbt 测试为 WARN（与 06patch 一致），数据异常记录告警并继续构建；ODS 结构检查和 SQL 执行错误仍会阻止构建。降级不会修正数据，重复编号、缺失父级或非标准取值仍会影响下游统计。

宏与依赖包：本包不声明 dbt 依赖包，也不携带 dbt_packages/。macros/ 中与平台同名的宏（dts_schema_only、ensure_date_helpers、get_custom_schema、nullif_placeholder、parse_numeric_safe）与平台运行时逐字节一致，只供包自身的隔离构建使用；dbt_project.yml 的 on-run-start 同样只在隔离构建中生效，平台运行时由自身的同名钩子创建 public.dts_try_to_date。业务宏一律带业务前缀，不与平台宏重名。

详见 package-contract.yml、package-build-evidence.json 及 docs/metric-registry.json。历史合包只能用于来源追溯；线上已有 EQP 模型归属迁移需要另行预览，不能直接删除旧模型或复用两个项目去覆盖同名物理表。
