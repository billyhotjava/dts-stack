# 运维与信息化年度工作成果数仓模型 (v2.0)

本工程（`om_work_analytics` v2.0.0）共包含 **34 个 dbt 模型**（7 张 ODS 源表、7 个 STG 最新批次清洗视图、4 张 DIM 标准 ASCII 维度表、6 张 DWD 明细事实表、2 张 DWS 汇总表、8 张 ADS 大屏应用表），完整支撑 `05-applications/current/v1/` 下 6 张 DTS 原生大屏（72 个预置 SQL 的数据组件）。

| 层级 | 模型 | 粒度和用途 |
| --- | --- | --- |
| ODS (`7`) | `ods_om_build_milestone`、`ods_om_build_empower`、`ods_om_ticket`、`ods_om_security_log`、`ods_om_ops_ledger`、`ods_om_research_task`、`ods_om_team_governance` | 每条离线文件接入记录一行（`dts_schema_only`）。按完整台账追加落库，自动生成主键 `id` 并保留历史批次与 `_dts_*` 接入元数据。 |
| STG (`7`) | `stg_om__build_milestone`、`stg_om__build_empower`、`stg_om__ticket`、`stg_om__security_log`、`stg_om__ops_ledger`、`stg_om__research_task`、`stg_om__team_governance` | 自动选取每张 ODS 表最近一次非空执行批次（`_dts_execution_id` / `_dts_batch_id` / `_dts_import_time`），完成编码归一化与日期/数值类型转换。 |
| DIM (`4`) | `dim_om_workstream`、`dim_om_ticket_status`、`dim_om_ticket_type`、`dim_om_work_category` | 统一采用稳定大写 ASCII 主键编码（`BUILD`、`SECURITY`、`OPS`、`RESEARCH`、`TEAM` 及 `OM-*` 标准细分类别码），解耦自然语言展示名称。 |
| DWD (`6`) | `biz_dwd_om_build_milestone`、`biz_dwd_om_ticket`、`biz_dwd_om_security_log`、`biz_dwd_om_ops_ledger`、`biz_dwd_om_research_task`、`biz_dwd_om_team_governance` | 最新快照业务明细事实表，关联标准维度并计算月份/季度归期、偏差天数与核心 SLA 可用率。 |
| DWS (`2`) | `biz_dws_om_system_workstream`、`biz_dws_om_monthly_achievement` | 按系统×职责汇总工单，以及按 1–12 自然月汇总四大战略方向的月度发生量与年内累计值。 |
| ADS (`8`) | `biz_ads_om_build_milestone`、`biz_ads_om_build_empower`、`biz_ads_om_ticket`、`biz_ads_om_security_log`、`biz_ads_om_ops_ledger`、`biz_ads_om_research_task`、`biz_ads_om_team_governance`、`biz_ads_om_monthly_trend` | 直接面向 `05-applications/current/v1/` 六张大屏提供统一数仓应用层查询入口。 |

## 本机隔离复核与离线打包

从仓库根目录运行（使用隔离的临时 `postgres:17.6` 容器、`dts-dbt:1.10.0` 镜像及 `ModelPackageOfflineCheck` 离线打包器）：

```bash
python3 worklog/v2.2.4/s10/req/om/03-modeling/build_local_package.py \
  --platform-jar .local/build/source/dts-platform/target/dts-platform-2.2.4-SNAPSHOT.jar \
  --output-dir "$(mktemp -d)"
```

脚本自动完成：
1. 创建全部 7 张 `public.ods_om_*` 表并导入 `02-ingestion/` 下全部 7 份 CSV 样例（共 1,557 行）；
2. 连续执行两轮导入与 `dbt build`（复核重复导入后 ODS 保留 3,114 行历史、ADS 保持最新快照不变，全部 dbt 数据质量与跨表对账测试通过）；
3. 针对真实构建出的 `public.biz_ads_om_*` 表逐条执行 `05-applications/current/v1/*.json` 的 **72 条大屏 SQL 查询**。
4. 生成 `manifest.json` / `catalog.json`，打包并通过 DTS 平台 `ModelPackageOfflineCheck` 离线校验（0 错误、0 警告）。

[指标口径手册](dbt/docs/metric-handbook.md) · [指标注册清单](dbt/docs/metric-registry.json) · [ODS 表结构](dbt/ods-tables.json) · [文件接入契约](dbt/file-ods-contract.json)
