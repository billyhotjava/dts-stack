# CEPRI RES 数据模型与大屏离线交付

[模型 ZIP](cepri-res-dbt-model-v1.zip) · [大屏实例 JSON](../../../05-applications/res/current/cepri-res-simulation.json) · [SHA256SUMS](SHA256SUMS) · [平台离线检查](platform-offline-check.json)

## 接入后顺序

1. 在「离线文件接入」绑定 RES 项目专用表，导入文件并在生效修订登记中核对算例、采样点数和质量。
2. 在项目专用 PostgreSQL 数据库执行[绑定 SQL](../../../02-ingestion/res/bind-res-input.sql)，参数为 `psql -v registry_schema=… -v target_schema=… -v target_table=… -v source_id=… -f bind-res-input.sql`。`source_id` 是 RES 项目绑定的数据源 UUID。该脚本用于创建新的 `cepri_res_input` schema，一个输入 schema 只绑定一个项目。向 dbt 执行身份授予该 schema 的使用权限及 `res_series`、`res_effective_revision`、`res_channel_profile` 的读取权限。
3. 在 DTS 模型工作台的「逆向建模」导入模型 ZIP，选定规划，映射三张来源并确认风电数据域、设计仿真业务过程和应用归属。按现场授权发布并构建模型。DWS 通道统计采用表物化，来源有新增生效修订或历史修订变更时，先更新来源，再运行 `dbt build` 刷新统计。
4. 在「数据大屏 → 从文件新建」导入大屏 JSON，绑定模型实际所在数仓并确认数据密级。实例 SQL 默认使用 `public` schema，同时查询 ADS、DWD 和 DWS。若模型发布到其他 schema，把各组件的模型引用改成实际 schema 后预览。

当修订登记与接入目标分属两个数据库时，使用现场授权的方式将项目范围内的 `wind_res_effective_revision` 和 `wind_res_quality_report` 投影到 `registry_schema`。投影随生效修订同步，按绑定数据源和目标表限定范围。数仓管理员按实际大屏查看范围登记资产和权限，按单个来源任务授权的读取使用已有的 RES 分析入口。

## 模型与大屏

| 模型 | 粒度和用途 |
|---|---|
| `biz_dwd_res_series` | 每个生效修订、每个原始时刻。保留 188 个采样字段，按任务、执行、文件标识、文件摘要及批次核对来源 |
| `biz_dws_res_channel_stats` | 每个生效修订、每个采样通道。提供点数、零值数、均值、最小最大值和绝对峰值的带符号读数、时间及原件行号 |
| `biz_ads_res_case_overview` | 每个生效修订。提供算例总览、风速和功率散点及质量覆盖 |
| `biz_ads_res_load_peak` | 每个生效修订、每个已释义通道。支持按部件筛选、跨算例排名和峰值定位 |
| `biz_ads_res_response_5s` | 每个生效修订、每个 5 秒时间桶。提供纵向风速、发电功率及风轮转速三条基准曲线 |

大屏可按部件选择通道，在同一时间轴对比算例 A/B，并查看该通道的全段峰值排名和原件行号。时间筛选作用于曲线的 5 秒均值桶。峰值按原件采样点计算，绝对值相同时定位最早时刻。来源中的 123 个待释义通道保留在模型，质量区单列模板中有定义但本批文件未提供的 12 个通道。

## 本机 DTS 验证（2026-12-17）

- 25 份原件全部写入项目专用表并生成正式生效修订，共 150,025 个时刻。每份 6,001 个时刻，覆盖 50–650 秒。逐份核对 25 个 SHA-256，抽查 75 个时刻的 189 列，核对全部 4,700 行通道统计。
- `dbt build` 已在独立项目数仓的 `cepri_res_live` schema 建成 4 个视图和 1 张表，14 项测试全部通过。DTS 离线检查为 0 错误、0 告警。工作台导入批次 `a1e1115d-5172-4731-afdb-63c89b7fa112` 已更新「部门公共层」规划中的 5 个草稿。工作台构建配置仍显示 `NOT_CERTIFIED`，本次模型数据由本机 dbt CLI 构建。
- 本机用 `test1` 验证大屏草稿的指标、曲线、排名和明细。页面显示 188 个采样通道、65 个已释义通道、123 个待释义通道、12 个模板未提供通道及 77 条全零提示。发电机转速 A/B 对比各有 121 个时间桶，明细可定位峰值时间和原件行号。[本机草稿预览](https://dts.dev.yuzhicloud.com/#/bi/screens/1/preview?mode=draft)
