# 质量域（不合格品管控）交付说明

当前交付包为 [quality-dbt-model-20261125-r1-integrated.zip](quality-dbt-model-20261125-r1-integrated.zip)。本包服务于《质量不合格品管控看板》（`s10-quality-ncr-board.json`），包含 **10 个 SQL 节点、9 个可导入模型、1 个 STG 技术节点、0 个外部来源、57 项 dbt 数据测试**。

## 当前交付文件

- 模型包：[quality-dbt-model-20261125-r1-integrated.zip](quality-dbt-model-20261125-r1-integrated.zip)（[SHA256](quality-dbt-model-20261125-r1-integrated.zip.sha256)）
- 隔离构建与验证记录：[quality-integrated-build-evidence-20261125-r1.json](quality-integrated-build-evidence-20261125-r1.json)
- 平台离线导入检查（0 错误 / 0 告警）：[quality-platform-offline-check-20261125-r1.json](quality-platform-offline-check-20261125-r1.json)
- 大屏 14 条 SQL × 7 组筛选验证结果：[screen-sql-results.json](screen-sql-results.json)
- 测试数据与字段映射：[ods_quality_nonconforming.xlsx](../../../02-ingestion/quality/ods_quality_nonconforming.xlsx)、[ods_quality_nonconforming.csv](../../../02-ingestion/quality/ods_quality_nonconforming.csv)、[excel-mapping.json](../../../02-ingestion/quality/excel-mapping.json)
- 大屏 JSON：[s10-quality-ncr-board.json](../../../05-applications/quality/current/s10-quality-ncr-board.json)

## 模型清单（`quality_ncr_analytics`）

1. `ods_quality_nonconforming`（SOURCE / ODS_RAW）：不合格品记录台账（26 业务 `text` 列 + `id` + 10 `_dts_*` 技术列，共 37 列均含中文注释；其中 `resp_unit` 为责任单位即部门名称，`dept_contact` 为科室联系人）
2. `stg_quality__nonconforming`（TECHNICAL / STG，随依赖携带）：按责任单位（部门）取最新批次快照，清洗文本占位符、解析发起日期、数量与经济损失（万元，3 位小数）
3. `dim_quality_inspection_type`（DIMENSION / DWD）：检验类别（`IT-PROCESS` 过程检验、`IT-INCOMING` 入所检验、`IT-FINAL` 最终检验、`IT-UNKNOWN` 未识别）
4. `dim_quality_characteristic_class`（DIMENSION / DWD）：产品特性分类（`CC-GENERAL` 一般件、`CC-IMPORTANT` 重要件、`CC-UNKNOWN` 未识别）
5. `dim_quality_closure_status`（DIMENSION / DWD）：闭环状态（`CS-CLOSED` 已闭环、`CS-OPEN` 未闭环、`CS-UNKNOWN` 未识别）
6. `biz_dwd_quality_nonconforming`（FACT / DWD）：不合格品明细事实表
7. `biz_dws_quality_ncr_by_project`（SUMMARY / DWS）：按项目汇总（总记录数、未闭环数、已闭环数、闭环率、经济损失总额）
8. `biz_dws_quality_ncr_by_unit`（SUMMARY / DWS）：按责任单位（部门）汇总
9. `biz_dws_quality_ncr_by_unit_inspection`（SUMMARY / DWS）：按责任单位（部门） × 检验类别汇总
10. `biz_ads_quality_ncr_board`（APPLICATION / ADS）：大屏应用宽表

## 导入顺序

1. 在逆向建模上传 `quality-dbt-model-20261125-r1-integrated.zip`，确认 `QUALITY` 数据域、业务过程 `quality_ncr`、数据集市 `QUALITY_MART` 与主题域 `QUALITY_NCR_OVERVIEW` 的现场映射。
2. 构建 `ods_quality_nonconforming` 空表；按 `02-ingestion/quality/excel-mapping.json` 将 `ods_quality_nonconforming.xlsx`（Sheet：`不合格品记录台账`）接入，开启自动 `id`。
3. 构建下游 DIM / DWD / DWS / ADS 模型，核对基准数据：总记录数 48、未闭环 18、经济损失总额 129.060 万元、闭环率 62.5%。
4. 导入大屏 `05-applications/quality/current/s10-quality-ncr-board.json`，选择目标数据库替换 `{{DATABASE_ID}}`，验收筛选、9 项业务指标/图表/明细及空结果表现。

> 注：本包当前已在本机 `linux/amd64` 隔离 PostgreSQL 17.6 + `dts-dbt:1.10.0` 及 `dts-platform:1.0.0` `ModelPackageOfflineCheck` 全部通过（0 errors, 0 warnings）；如需鲲鹏 `linux/arm64` 正式交付与现场部署，请在同步提交后于远程鲲鹏环境执行正式构建与页面验收。
