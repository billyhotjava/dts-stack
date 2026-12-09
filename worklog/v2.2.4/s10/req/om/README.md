# 运维与信息化年度工作成果大屏

围绕 **① 系统建设、② 信息安全、③ 运维与技术支撑、④ 专用网络科研课题** 四大核心战略方向与 **⑤ 队伍与职责保障** 底座，提供统一财务冰川蓝（`glacier`）风格的 **6 张 DTS 原生联动大屏**（1 张全域总览 + 5 张专题详情大屏），同时交付 **正式版（对接 dbt 数仓模型）** 与 **静态演示版（免库可直接在线编辑表格数据）**。

## 交付内容总览

[V2 与 V3 单文件离线对照](05-applications/current/index.html)包含六个页面的双版截图，可并排查看并分别下载两版 DTS 导入包。

| 目录 / 内容 | 文件清单 | 用途说明 |
| --- | --- | --- |
| 方案与可视化导览页 | [v2 方案与交互预览](index-v2.html) · [v1 初始方案](index.html) | 完整大屏设计说明、指标口径、组件映射与交付物导航 |
| 01 规划与收数模板 | [指标与取数清单](01-planning/指标与取数清单.md) · [数据收集模板 (.xlsx)](01-planning/运维工作大屏-数据收集模板.xlsx) | 覆盖全部 7 张业务台账工作表的现场收数模板与口径约定 |
| 02 数据接入样例与模板 | [7 表合并空模板 (.xlsx)](02-ingestion/ods_om_annual-templates.xlsx) · `ods_om_*.csv`（7 份样例共 1,557 行）· `ods_om_*-template.csv`（7 份空模板） | 供 DTS「数据接入 → 文件接入」对齐 7 张 `public.ods_om_*` 源表导入 |
| 03 dbt 数仓建模工程 | [建模说明](03-modeling/README.md) · [一键验证打包脚本](03-modeling/build_local_package.py) · [指标注册表](03-modeling/dbt/docs/metric-registry.json) | `om_work_analytics` v2.0.0（34 个模型：7 ODS + 7 STG + 4 DIM + 6 DWD + 2 DWS + 8 ADS） |
| 05 v1 DTS 原生大屏 (`current/v1/`) | [01 全域总览](05-applications/current/v1/01-om-overview.json) · [02 系统建设](05-applications/current/v1/02-om-build-detail.json) · [03 信息安全](05-applications/current/v1/03-om-security-detail.json) · [04 运维支撑](05-applications/current/v1/04-om-support-detail.json) · [05 专网科研](05-applications/current/v1/05-om-research-detail.json) · [06 队伍保障](05-applications/current/v1/06-om-team-detail.json) | 原有 6 份大屏配置，默认使用静态样例。72 个数据组件预置 `{{DATABASE_ID}}` 和 `public.biz_ads_om_*` SQL，现场数据就绪后可切换至 SQL 模式。 |
| 05 V2 台账核对版 (`current/v2/`) | [离线大屏](05-applications/current/v2/index.html) · [01 总览](05-applications/current/v2/01-om-overview.json) · [02 系统建设](05-applications/current/v2/02-om-build-detail.json) · [03 信息安全](05-applications/current/v2/03-om-security-detail.json) · [04 运维支撑](05-applications/current/v2/04-om-support-detail.json) · [05 专网科研](05-applications/current/v2/05-om-research-detail.json) · [06 队伍保障](05-applications/current/v2/06-om-team-detail.json) | 保留白色评审布局，按三网、工作事项和责任分组查阅明细。 |
| 05 V3 图表汇报版 (`current/v3/`) | [01 总览](05-applications/current/v3/01-om-overview.json) · [02 系统建设](05-applications/current/v3/02-om-build-detail.json) · [03 信息安全](05-applications/current/v3/03-om-security-detail.json) · [04 运维支撑](05-applications/current/v3/04-om-support-detail.json) · [05 专网科研](05-applications/current/v3/05-om-research-detail.json) · [06 队伍保障](05-applications/current/v3/06-om-team-detail.json) | 用月度甘特、占比条、趋势、分解图呈现同年度工作成果。 |
| 05 静态演示版 (`static-demo/`) | `05-applications/static-demo/01-om-overview.json` .. `06-om-team-detail.json` | 冻结静态基线，无数据库环境下导入即可在右侧面板直接编辑表格数据 |
| 06 模型交付包与校验报告 | [dbt 模型包 (.zip)](06-delivery/om-dbt-model-20261208-r1-local-validation.zip) · [SHA256](06-delivery/om-dbt-model-20261208-r1-local-validation.zip.sha256) · [离线校验报告 (.json)](06-delivery/om-platform-offline-check-20261208-r1.json) | 经 `ModelPackageOfflineCheck` 离线打包与 PostgreSQL 17.6 实库对账通过 |

在 DTS 大屏管理中按所选版本逐个导入六份 JSON。沿用各文件顶层的 `name`，专题导航和返回总览会按名称定位。两版导入时均可留空数据库，数据组件默认使用静态 JSON。安全工单、防火墙拦截及登录 Key 借还的月度趋势均按 ODS 样例汇总。

## 7 张 ODS 源表与 8 张 ADS 应用表映射

| 专题方向 | ODS 文件接入表 (`02-ingestion/`) | ADS 应用层表 (`public.biz_ads_om_*`) | 服务大屏 |
| --- | --- | --- | --- |
| ① 系统建设 | `ods_om_build_milestone`（34 条已验收里程碑）<br>`ods_om_build_empower`（6 个核心业务部门赋能） | `biz_ads_om_build_milestone`<br>`biz_ads_om_build_empower` | `01-om-overview`<br>`02-om-build-detail` |
| ② 信息安全 | `ods_om_ticket`（含 188 单安全办结工单）<br>`ods_om_security_log`（84 条防火墙/审计/SIEM 月报） | `biz_ads_om_ticket`<br>`biz_ads_om_security_log` | `01-om-overview`<br>`03-om-security-detail` |
| ③ 运维支撑 | `ods_om_ticket`（含 585 单运维办结工单）<br>`ods_om_ops_ledger`（624 条装机/设备借还/Key借还/配置变更） | `biz_ads_om_ticket`<br>`biz_ads_om_ops_ledger` | `01-om-overview`<br>`04-om-support-detail` |
| ④ 专网科研 | `ods_om_research_task`（12 项阶段任务与 6 项评审成果） | `biz_ads_om_research_task` | `01-om-overview`<br>`05-om-research-detail` |
| ⑤ 队伍保障 & 趋势 | `ods_om_team_governance`（24 条队伍配置/系统SLA/AB角/雷达评分） | `biz_ads_om_team_governance`<br>`biz_ads_om_monthly_trend`（1–12 月汇总） | `01`..`06` 全部 6 张大屏 |

## DTS 部署操作顺序

1. **导入 dbt 模型包**：在 **数据建模** 模块导入 `06-delivery/om-dbt-model-20261208-r1-local-validation.zip`，先登记并初始化全部 7 张 `public.ods_om_*` 表。
2. **文件接入业务台账**：在 **数据接入 → 文件接入** 分别上传 7 份 UTF-8 CSV（或按 `ods_om_annual-templates.xlsx` 工作表导入），选择追加批次与自动主键 `id`。
3. **运行 dbt 加工与质量校验**：执行 `om_work_analytics` 模型构建与测试，生成 `public.biz_ads_om_*` 应用表（重复上传同一批次文件只取最近一次有效批次）。
4. **导入 DTS 大屏 JSON**。在 **可视化大屏** 模块依次导入 `05-applications/current/v1/01-om-overview.json` 至 `06-om-team-detail.json`。
   - **免库评审模式（默认）**：若现场尚未准备源数据，导入时可不选数据库，所有组件默认展示内置静态 JSON 样例，且可在右侧「数据」面板直接以 JSON 或表格方式修改数据；
   - **对接 dbt 实库模式**：导入时勾选目标数仓数据源（自动绑定全部 72 处 `{{DATABASE_ID}}`），待 dbt 跑完 `public.biz_ads_om_*` 后在对应组件右侧切换至「SQL 模式」即可直接取数（此前预置的 SQL 语句完整保留）。
