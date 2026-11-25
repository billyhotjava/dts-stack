# 质量域（不合格品管控）交付说明

[quality-dbt-model-20261125-r1-integrated.zip](quality-dbt-model-20261125-r1-integrated.zip) 是原隔离验证包，所记录的源码提交早于质量域源码入库。已修复的模型位于 [dbt 源码目录](../../../03-modeling/quality/dbt/index.html)，待从包含修复的已提交版本正式出包。模型包含 **10 个 SQL 节点、9 个可导入模型、1 个 STG 技术节点、0 个外部来源、54 项 dbt 数据测试**。

## 当前交付文件

- 模型包：[quality-dbt-model-20261125-r1-integrated.zip](quality-dbt-model-20261125-r1-integrated.zip)（[SHA256](quality-dbt-model-20261125-r1-integrated.zip.sha256)）
- 隔离构建与验证记录：[quality-integrated-build-evidence-20261125-r1.json](quality-integrated-build-evidence-20261125-r1.json)
- 平台离线导入检查（0 错误 / 0 告警）：[quality-platform-offline-check-20261125-r1.json](quality-platform-offline-check-20261125-r1.json)
- 大屏 14 条 SQL × 7 组筛选验证结果：[screen-sql-results.json](screen-sql-results.json)
- 测试数据与字段映射：[ods_quality_nonconforming.xlsx](../../../02-ingestion/quality/ods_quality_nonconforming.xlsx)、[ods_quality_nonconforming.csv](../../../02-ingestion/quality/ods_quality_nonconforming.csv)、[excel-mapping.json](../../../02-ingestion/quality/excel-mapping.json)
- 大屏 JSON：[s10-quality-ncr-board.json](../../../05-applications/quality/current/s10-quality-ncr-board.json)

## 模型清单（`quality_ncr_analytics`）

1. `ods_quality_nonconforming`（SOURCE / ODS_RAW）：不合格品记录台账（26 业务 `text` 列 + `id` + 10 `_dts_*` 技术列，共 37 列均含中文注释；其中 `resp_unit` 为责任单位即部门名称，`dept_contact` 为科室联系人）
2. `stg_quality__nonconforming`（TECHNICAL / STG，随依赖携带）：取跨部门整份台账的最新非空批次，清洗占位符并解析日期、数量和金额
3. `dim_quality_inspection_type`（DIMENSION / DWD）：检验类别（`IT-PROCESS` 过程检验、`IT-INCOMING` 入所检验、`IT-FINAL` 最终检验、`IT-UNKNOWN` 未识别）
4. `dim_quality_characteristic_class`（DIMENSION / DWD）：产品特性分类（`CC-GENERAL` 一般件、`CC-IMPORTANT` 重要件、`CC-UNKNOWN` 未识别）
5. `dim_quality_closure_status`（DIMENSION / DWD）：闭环状态（`CS-CLOSED` 已闭环、`CS-OPEN` 未闭环、`CS-UNKNOWN` 未识别）
6. `biz_dwd_quality_nonconforming`（FACT / DWD）：不合格品明细事实表
7. `biz_dws_quality_ncr_by_project`（SUMMARY / DWS）：按项目汇总（总记录数、未闭环数、已闭环数、闭环率、经济损失总额）
8. `biz_dws_quality_ncr_by_unit`（SUMMARY / DWS）：按责任单位（部门）汇总
9. `biz_dws_quality_ncr_by_unit_inspection`（SUMMARY / DWS）：按责任单位（部门） × 检验类别汇总
10. `biz_ads_quality_ncr_board`（APPLICATION / ADS）：大屏应用宽表

## 导入顺序

1. 在逆向建模上传正式构建的质量模型包，确认 `QUALITY` 数据域、业务过程 `quality_ncr`、数据集市 `QUALITY_MART` 与主题域 `QUALITY_NCR_OVERVIEW` 的现场映射。
2. 构建 `ods_quality_nonconforming` 空表。按 `02-ingestion/quality/excel-mapping.json` 将 `ods_quality_nonconforming.xlsx`（工作表 `不合格品记录台账`）整份接入，开启自动 `id`。正式打包在隔离库首建后执行文件接入定义中的中文注释语句，并核对 26 个 `text` 业务列和 37 个列注释。
3. 构建下游 DIM / DWD / DWS / ADS 模型，核对基准数据：总记录数 48、未闭环 18、经济损失总额 129.060 万元、闭环率 62.5%。
4. 导入大屏 `05-applications/quality/current/s10-quality-ncr-board.json`，选择目标数据库替换 `{{DATABASE_ID}}`，验收筛选、9 项业务指标/图表/明细及空结果表现。

> r1 的构建和看板 SQL 记录来自本机 `linux/amd64` 隔离环境，对应原包。修复后的鲲鹏 `linux/arm64` 模型包在同步已提交源码后，通过仓库 `build_packages.py --domain quality` 正式入口生成，现场发布和页面验收另行记录。
