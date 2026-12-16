# CEPRI RES · 数据模型与大屏离线交付

[模型 ZIP](cepri-res-dbt-model-v1.zip) · [大屏实例 JSON](../../../05-applications/res/current/cepri-res-simulation.json) · [SHA256SUMS](SHA256SUMS) · [平台离线检查](platform-offline-check.json)

## 接入后顺序

1. 在离线文件接入完成 RES 项目专用表绑定、文件导入和修订核验，确认平台能列出有效算例。
2. 在项目数仓准备 dbt 的两个来源。由授权的仓库管理员核实源库、目标表、修订范围和密级，在项目专用数据库执行[绑定 SQL](../../../02-ingestion/res/bind-res-input.sql)。使用 `psql -v registry_schema=… -v target_schema=… -v target_table=… -v source_id=… -f bind-res-input.sql`，其中 `source_id` 为 RES 项目绑定的数据源 UUID。向 dbt 执行身份单独授权读取 `cepri_res_input.res_series` 和 `cepri_res_input.res_effective_revision`。同一个数据库中的该输入 schema 只绑定一个项目。
3. 在 DTS 模型工作台的「逆向建模」导入模型 ZIP。规划内确认上述两个来源及包内风电数据域、设计仿真业务过程和应用归属，按现场授权发布并构建模型。
4. 在「数据大屏 → 从文件新建」导入大屏 JSON，绑定包含 ADS 的同一个项目数仓，选择与数据一致的密级并预览。实例查询使用 `public.biz_ads_res_*`。若目标方案发布到其他 schema，应将 JSON 中的这些引用一并改成实际发布 schema。

如果接入修订登记和项目数仓在不同 PostgreSQL 数据库，先用现场批准的只读联通方式，将 `wind_res_effective_revision` 和 `wind_res_quality_report` 投影到项目数仓的 `registry_schema`，再执行步骤 2。投影需随项目生效修订同步，并保留绑定数据源和目标表。

大屏通过 DTS 的 SQL 数据源和 ADS 资产授权读取数据。发布对象须有查看项目内该批发布数据的权限。若使用人之间还需要按单个来源任务限制可见性，应按可发布范围建立独立投影，或使用已有按任务授权的 RES 分析入口。

## 模型与图表

| 模型 | 粒度和用途 |
|---|---|
| `biz_dwd_res_series` | 每个生效修订和原始时刻。按任务、执行、文件标识、文件摘要和批次核对来源 |
| `biz_dws_res_channel_stats` | 每个生效修订和通道。十个已定义通道的点数、均值、极值及最早绝对峰值位置 |
| `biz_ads_res_case_overview` | 每个生效修订。算例总览、纵向风速与功率散点、质量覆盖 |
| `biz_ads_res_load_peak` | 每个生效修订和载荷通道。七个部件通道的排行、带符号峰值、任务、物理行 |
| `biz_ads_res_response_5s` | 每个生效修订和 5 秒桶。算例 A/B 三条响应曲线 |

模型采用 PostgreSQL 视图，修订切换由受控输入决定。大屏全段统计按完整点或入库质量快照计算。曲线以 5 秒桶均值绘制，共用时间轴，缺失桶留空。时间筛选作用于绘图桶，载荷排行及峰值定位仍按全时段。条件筛选仅展示已确认的工况。

## 本机 DTS 验证（2026-12-16）

- 25 份 RES 经 DTS 离线文件入口解析，逐份核对 SHA-256、6,001 个时刻和 50–650 秒范围。入库任务准入返回 `TARGET_ASSET_UNRESOLVED`，平台的生效修订登记为 0。取本次解析结果和校验过的原件在独立验收数仓建立测试输入。样本修订和任务标识仅供验收，峰值可按原始文件和行号核对。
- 模型包已适配平台字段类型。分析模型输出的算例和修订标识采用文本，来源层的 UUID 保持原类型。模型包同时声明了直接引用的 ODS 来源层级。两张测试输入表登记到 DTS 配置的执行目标 `biadmin` 内的 `cepri_res_input` schema。逆向建模导入批次 `8a84df5d-da78-41ff-ae80-6a3029fc306c` 创建了 5 个草稿，归属「部门公共层」规划。离线检查为 0 错误、0 告警，运行配置显示 `NOT_CERTIFIED`。
- 用 dbt CLI 在独立验收数仓构建 5 个视图，13 项数据测试全部通过。14 条大屏 SQL 在 5 种筛选条件下通过，共核对 25 个算例、150,025 个原始时刻和 77 条全零通道提示。双算例的塔底 My 峰值为 58,120 kN·m（546.4 秒，原件第 4,968 行）和 41,210 kN·m（179.4 秒，原件第 1,298 行）。
- 大屏通过「从文件新建」创建草稿并绑定独立验收数仓，页面可打开。实际组件请求返回 `SEC_FORBIDDEN`，审计原因为 `CLASSIFICATION_REQUIRED`。三张 ADS 资产已设为「内部」，当前大屏 SQL 查询链路仍缺失资产密级，图表页面联调尚未通过。[本机草稿预览](https://dts.dev.yuzhicloud.com/#/bi/screens/1/preview?mode=draft)
