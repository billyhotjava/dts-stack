# 运维工单数仓模型

| 层级 | 模型 | 粒度和用途 |
| --- | --- | --- |
| ODS | `ods_om_ticket` | 每条离线文件记录一行。接入按完整工单台账追加，数据库生成 `id`，保留历史批次和接入信息。 |
| STG | `stg_om__ticket` | 选最近一次非空接入批次，清理文本和编码，转换四个日期字段。 |
| DWD 维度 | `dim_om_workstream`、`dim_om_ticket_status`、`dim_om_ticket_type` | 按稳定编码维护职责、状态和工单类别及显示名称。 |
| DWD 明细 | `biz_dwd_om_ticket` | 最新快照每张工单一行，计算待办、办结、逾期、高优及近 30 天标记。 |
| DWS | `biz_dws_om_system_workstream` | 每个快照日期、职责和系统一行，汇总新增、办结、待办等工单量。 |
| ADS | `biz_ads_om_ticket` | 最新快照每张工单一行，为大屏指标、趋势和明细提供同一数据来源。 |

最新批次按接入时间确定，同一时刻以最后入库行号为序。正常文件接入以 DTS 执行编号划分批次。选取最新批次后用文件里的 `snapshot_date` 作为统计日期，提交前应确保文件日期符合本次更新。更正既有数据时重新导入整份台账。空文件无法形成新快照，ODS 从未有数据时 ADS 返回空结果。台账包含混合快照日期、重复工单编号、非法状态和日期关系、职责编码和工单类别不匹配时，`dbt build` 会失败。修正并重新接入完整文件后再运行数据加工。

## 本机复核

从仓库根目录运行。需要 Java 21、包含离线检查器的 DTS 平台 JAR、Docker，以及仓库 `imgversion.conf` 指定的本地 PostgreSQL 和 dbt 镜像。

```bash
python3 worklog/v2.2.4/s10/req/om/03-modeling/build_local_package.py \
  --platform-jar .local/build/source/dts-platform/target/dts-platform-2.2.4-SNAPSHOT.jar \
  --output-dir "$(mktemp -d)"
```

脚本使用临时 PostgreSQL，先创建 ODS，再用样例连续构建两轮并对账。最后生成 dbt manifest、catalog，打包并调用 DTS 离线检查。ZIP 仅含模型及相关说明，样例 CSV 单独接入。包内 `source-provenance.json` 记录本机工作区源码和样例哈希。安装环境中的数据域、数据源和大屏发布由目标环境配置。

[指标口径手册](dbt/docs/metric-handbook.md) · [文件接入结构](dbt/file-ods-contract.json)
