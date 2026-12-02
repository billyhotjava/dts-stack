# DTS 数据管理平台 v2.2.5 用户操作手册与培训计划材料

- **对应协议事项**：`2.4.1-10` / `PG-076`（用户操作手册）、`PG-077`（产品在线帮助入口）、`2.4.1-12` / `PG-097`（培训计划与培训材料）、`PG-099`（人员等 ≥3 个主数据实例文档）、`PG-116`（用户及三员培训实施记录模板） / `T090`、`T092`
- **基线与联动说明**：本手册完整对齐 `v2.2.5 @ b226dfb35` 产品前端在线帮助中心（`HelpCenter`，`source/dts-platform-webapp/src/features/help-center/helpTopics.ts` 全部 **23 个正式帮助主题**）并承接既有 `docs/user-guide/`（`getting-started.md`、`stage-guide.md`、`publication.md`、`dbt-offline-package.md`）；独立三员分立详细操作与运维 Runbook 见 [15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)。
- **交付状态**：**阶段 1 全功能域用户操作手册、23 项在线帮助主题端到端指引、4 角色完整培训计划/课程表/实操演练题/考核签到模板及 3 个主数据实例文档已交付；终版实机截图补全、Office/PDF 导出及甲方现场培训签到归档待阶段 3–4 正式包部署后完成。**

---

## 1. 平台 12 大核心能力域全景速览（`v2.2.5 @ b226dfb35`）

| 能力域 | 菜单入口路由 | 核心功能与 v2.2.5 关键增强 | 对应在线帮助主题 |
|---|---|---|---|
| **01. 统一门户与工作台** | `/workbench`、`/workbench/todo` | 个人工作台视图切换、需求反馈（`RequirementFeedbackPanel`）、顶栏 `<NotificationBell />`（质量预警/报表新发布 `publish_seq`/待办提醒）与统一待办中心 | `overview`、`workbench` |
| **02. 数仓规划与主题域架构** | `/data-architecture`、`/data-modeling/planning` | 业务分类、数据域（含采购域 `PROCUREMENT`）、多层级主题域树（编码唯一/防环约束/受控移动）与数据集市规划 | `construction-planning` |
| **03. 数据标准与制度附件** | `/data-modeling/standards`、`/governance/standards/*` | 术语/数据元/码表/计量单位全生命周期、原生 `.xlsx/.xls/.csv` 批量导入（`StandardTabularReader`）、制度附件受控替换审批（待审隐藏与防双活） | `governance` |
| **04. 多源数据采集与入湖** | `/foundation/data-sources`、`/foundation/connections`、`/explore/etl` | JDBC（含达梦/金仓/高斯/Oracle/SQL Server）、REST API（快照/主键 Upsert）、Kafka（断点续传 + TLS/SSL）、5 类离线文件（Excel/CSV/JSON+JSONB/XML/Log）、PK 回看 Upsert 与 PG 无主键 `ctid` 排空 | `data-integration` |
| **05. 轻量数据填报与汇总** | `/foundation/data-sources/filling` | 模板设计、部门任务派发、在线网格录入 + Excel/RFC-4180 CSV 导入校验（失败阻断且不覆写草稿）、审核汇总入 ODS | `data-filling` |
| **06. 图形化建模、脚本与 dbt 上线** | `/data-modeling/dimensions`、`/explore/etl/scripts` | 12 类加工组件多目标编排、跨库源边界围栏与一键跳转接入引导、Python/SQL/Shell 受限沙箱真实执行、跨页批量发布、Airflow 受控 dbt 上线与重建 | `data-modeling`、`model-center`、`model-definition`、`model-implementation`、`model-verification`、`model-delivery`、`sql-modeling`、`visual-pipeline-sandbox` |
| **07. 元模型、非结构化资产与全生命周期** | `/catalog/metadata-management`、`/catalog/assets`、`/catalog/search` | 元模型自定义实体/属性/关系、非结构化业务文件资产纳管（密级清关 + 50 MB 校验）、海量资产无截断检索、草稿→发布→归档→临时/永久销毁严格审批 | `metadata-unstructured`、`assets` |
| **08. 数据安全、脱敏与备份恢复** | `/security/data-security`、`/governance/asset-grants` | 跨 6 通道统一行列权限与列脱敏、真实数据源敏感字段采样扫描、批量脱敏任务、隔离 Schema 备份与恢复演练 | `data-security-backup` |
| **09. 数据质量、告警清洗与血缘** | `/governance/rules/*`、`/governance/quality`、`/catalog/lineage` | 全量 SQL 规则核查（无千行截断）、自动告警与复检自动恢复、工单自动指派与转派、规则驱动受控清洗、表/字段血缘影响分析与质量门禁 | `quality-security-lineage` |
| **10. 指标中心、BI 大屏与报表工厂** | `/data-modeling/metrics`、`/bi/screens`、`/bi/report-factory` | 原子/派生/复合指标与自定义扩展属性、多页大屏模板与图片素材库、36 套内置离线 GeoJSON 地图、6 类交互与自适应缩放、卡片/大屏 PDF 与报告工厂 Word/PDF/Excel 导出 | `metric-workbench`、`metrics-bi` |
| **11. 开放数据服务与数据产品** | `/services/apis`、`/services/tokens`、`/catalog/data-products` | JSON/XML/CSV 三格式查询、元数据与字典接口、双白名单受控数据写入（含行级密级守卫）、访问令牌/IP/限流管控 | `services-products` |
| **12. 运维监控、审计与系统帮助** | `/ops/overview`、`/ops/alerts`、`/settings/help`、`/foundation/jdbc-drivers` | 组件健康与资源性能监控、自定义阈值告警与恢复闭环、受控补数、全链路六要素审计证据、JDBC 驱动管理与 23 主题在线帮助中心 | `operations`、`administration` |

---

## 2. 端到端用户操作指南（完整对齐在线帮助中心全部 23 主题）

> 门户任意页面均可通过顶部帮助入口或访问 `/settings/help?topic=<topicId>` 打开上下文关联在线帮助，以下 23 节与产品内置 `HELP_TOPICS` 一一对应。

### 主题 01：DTS 产品总览（`overview`）
- **入口**：`/workbench`、`/data-architecture`、`/foundation/data-sources`、`/catalog/assets`、`/bi/screens`
- **前置条件**：已获取有效 DTS 账号并由三员分配与岗位匹配的菜单和数据权限。
- **操作流程**：① 登录工作台查看个人待办、告警与高频快捷入口；② 通过多源接入或数据填报将数据稳定落入受管 ODS；③ 在数仓规划维护主题域与集市，进入建模工作区完成模型设计、编排加工与上线；④ 通过标准、元模型/非结构化资产、质量清洗与安全策略建立治理防线；⑤ 通过指标、探索分析、报告工厂、多页大屏与开放 API 向业务交付成果并在运维页闭环监控。
- **排障提示**：入口不可见时核对账号角色菜单与数据范围授权；不知从何入手时可在顶部搜索框直达模块与帮助主题。

### 主题 02：工作台与待办（`workbench`）
- **入口**：`/workbench`、`/workbench/todo`
- **操作流程**：① 切换数据管理/消费服务视图，查看个人 KPI、运行异常、最新通知（`<NotificationBell />` 支持质量告警与延迟/重发布报表精准推送）及「需求反馈」卡片提单；② 进入待办中心集中处理填报审核、标准附件替换审批、资产发布/归档/销毁审批与数据集访问申请；③ 点击单据直达业务页处置完成后返回核验状态刷新。

### 主题 03：多源数据接入与集成（`data-integration`）
- **入口**：`/foundation/data-sources`、`/foundation/data-sources/access/new`、`/foundation/connections`、`/explore/etl`
- **操作流程**：
  1. **JDBC/信创库接入**：选择 PostgreSQL、达梦 DM8、人大金仓、高斯/openGauss、MySQL、Oracle、SQL Server 或 ClickHouse，系统自动识别方言与驱动绑定状态；有主键表启用水位线 + 主键有界回看 + `DO_UPDATE` Upsert 防止同水位低主键漏采；无主键表支持 PG `ctid` 确定性排空或全量快照策略。
  2. **REST API / 用友 OPM 接入**：选择分页全量快照或按业务主键 Upsert 入湖，配置认证凭据、分页参数与字段映射后先采样预览。
  3. **Kafka 流式接入**：配置 Broker、Topic、消费组、JSON Path 字段映射及可选 TLS/SSL 证书鉴权，启停实时采集并查看消费位点检查点。
  4. **5 类离线文件直采**：支持 `.xlsx/.xls`、`.csv/.tsv`、`.json/.ndjson`（含 JSONB 半结构化入湖）、`.xml` 与 `.log/.txt` 日志解析，上传前自动做格式预检与逐行错误定位。
  5. 执行连接测试与首次采集，核对技术批次列（`_dts_task_id`、`_dts_batch_id`、`_dts_ingested_at`）与写入行数。

### 主题 04：轻量数据填报与汇总（`data-filling`）
- **入口**：`/foundation/data-sources/filling`
- **操作流程**：① 在「表单设计」新建填报模板，配置字段类型（文本/数值/日期/布尔/枚举）、必填与范围约束并发布（自动冻结任务版本快照）；② 在「任务派发」选择模板、填报周期、截止时间、责任部门与审核人下发任务；③ 填报人在「我的填报」在线网格录入，或下载模板后导入 `.xlsx`/RFC-4180 `.csv`——**若存在格式/日期/布尔/必填错误，系统阻断并精确定位到行且绝不覆写原已保存草稿**；④ 提交后由审核人通过或驳回，审核通过数据自动汇总落入受管 ODS 表。

### 主题 05：数据建模总览（`data-modeling`）
- **入口**：`/data-modeling`、`/data-modeling/dimensions`、`/data-modeling/metrics`
- **操作流程**：按「数仓规划确认 → 来源数据绑定与分层 → 维度/事实/汇总模型设计加工 → 编译、质量检查与构建验证 → 模型发布与血缘/资产/指标影响核对」五步完成模型建设；出现阶段阻塞时展开阻塞详情逐项处理。

### 主题 06：数仓规划、主题域与数据集市（`construction-planning`）
- **入口**：`/data-architecture`、`/data-modeling/planning`
- **操作流程**：① 维护业务分类、数据域（含采购域）、业务过程与 ODS/DWD/DWS/ADS 分层；② 在数据集市与主题域管理中维护多层级父子主题域树，系统自动执行编码唯一性、层级深度与父子防环校验；③ 调整归属使用受控移动功能，存在子主题域或已挂载模型时须先解除依赖再停用或删除。

### 主题 07：维度建模（`model-center`）
- **入口**：`/data-modeling/dimensions`
- **操作流程**：选择维度、贴源、明细、汇总或应用模型（亦支持从物理表逆向建模生成草稿）；填写业务粒度、主键、字段与标准绑定；进入加工配置选择结构化配置、多目标编排或高级 SQL/dbt 代码模式；验证通过后支持单模型或**跨页批量发布**（失败项保留错误明细以便修复重试）。

### 主题 08：模型定义（`model-definition`）
- **入口**：建模工作台步骤 1（逻辑设计）
- **操作流程**：确定模型类型与粒度 → 维护主键与字段口径并绑定已发布数据标准 → 仅对具有业务时间含义的字段标记“时间”作用（不改字段类型或已有数据）→ 保存逻辑设计并解决必填/约束校验提示。

### 主题 09：模型加工配置（`model-implementation`）
- **入口**：建模工作台步骤 2（加工配置）
- **操作流程**：按模型类型选择来源（维度表可读物理源或生成标准日期维度；明细表可读物理源或引用上游模型；汇总/应用表引用上游模型）；仅建空表结构时选择普通表+全量策略且保持空映射，目标表已存在时自动安全停止不覆盖；可视化转换遵循结构化白名单，复杂逻辑切换至代码模式或脚本沙箱。

### 主题 10：模型构建（`model-verification`）
- **入口**：建模工作台步骤 3（构建验证）
- **操作流程**：选择目标环境并核对源边界围栏检查（若误选跨数据库外部源表，点击提示旁的「一键跳转数据接入」按引导先入湖再建模）→ 触发构建并核验落库结果与日志 → 成功后转入模型交付或数据管理。

### 主题 11：模型交付（`model-delivery`）
- **入口**：建模工作台步骤 4（交付确认）
- **操作流程**：复核当前版本发布状态与构建成功记录 → 确认模型输出资产已完成目录登记并补齐负责人/业务说明 → 分别推进下游指标、报表、大屏与开放数据服务准备（资产或分析准备失败不等于目标表构建失败，避免盲目重复构建）。

### 主题 12：数据加工与上线（`sql-modeling`）
- **入口**：`/data-modeling`、`/ops/instances`
- **操作流程**：在模型树选中模型编写 SQL/dbt 逻辑 → 点击「编译」校验语法与 DAG 依赖 → 点击「测试」执行数据质量校验 → 在数据预览核对输出 → 通过质量门禁与发布门禁后由系统下发受控 selector/target 交由 Airflow 执行 `dbt build`；需重刷表时使用「数据输出 → 重建」触发受控 `full-refresh`（失败时保留原表数据）。

### 主题 13：多目标编排与脚本沙箱（`visual-pipeline-sandbox`）
- **入口**：`/explore/etl/scripts`、`/data-modeling/dimensions`、`/explore/etl`
- **操作流程**：① 在图形化加工流水线组合 12 类组件（含新增拆分 `SPLIT`、排序 `SORT` 及 `QUERY`、`SCRIPT`、`BULK_LOAD`）编排多目标写入，系统自动执行目标源围栏校验；② 在脚本工作台编写 Python/SQL/Shell 清洗脚本，保存通过静态安全检查后提交至受限沙箱（`python3 -I -S`）真实执行，实时查看标准输出日志、退出码，支持超时保护与手动取消。

### 主题 14：数据指标与扩展属性（`metric-workbench`）
- **入口**：`/data-modeling/metrics`、`/governance/indicators/dictionary`
- **操作流程**：维护原子/派生/复合指标与修饰词、时间周期、计量单位；支持「从模型创建」快速生成指标草稿；按需维护指标**自定义扩展属性**（文本/数值/枚举，随版本留存且支持检索筛选）；发布后在运行看板与指标商店跟踪消费与分子分母跨部门重算口径。

### 主题 15：数据标准、批量导入与附件审批（`governance`）
- **入口**：`/governance/standards/elements`、`/governance/standards/glossary`、`/governance/standards/reference`、`/governance/standards/units`、`/foundation/standard-package`
- **操作流程**：① 维护四类标准全生命周期并绑定至模型字段；② 批量建标时下载官方模板，直接上传原生 `.xlsx/.xls` 或 `.csv` 经预检校验无误后一键落库；③ 上传或替换制度标准附件自动进入替换审批流（待审附件审批前默认隐藏隔离，提交人可撤回，并发提交受唯一索引与悲观锁保护杜绝双生效）；④ 开启标准变更与质量规则自动联动同步。

### 主题 16：元模型管理与非结构化文件资产（`metadata-unstructured`）
- **入口**：`/catalog/metadata-management`、`/catalog/metadata`
- **操作流程**：① 在「数据源结构采集」拉取库/表/字段元数据并经暂存区审批发布；② 切换至「元模型管理」页签自定义元模型实体类型、扩展属性（文本/数值/枚举/布尔）与实体关系，并在资产详情维护属性值；③ 切换至「非结构化文件资产」页签上传文档、图纸、报告等业务文件（≤50 MB、扩展名白名单与 SHA-256 校验），标注数据域、密级与责任部门，执行在线预览、受控下载（校验用户密级清关）、版本替换与归档。

### 主题 17：资产全生命周期、销毁与目录检索（`assets`）
- **入口**：`/catalog/assets`、`/catalog/search`、`/catalog/datasets`
- **操作流程**：① 按关键词、数据域、密级、治理状态与标签检索海量目录（服务端 SQL 下推与有界归并，彻底消除 5,000 条截断）；② 核对资产血缘、质量评分与实时数据量；③ 严格按「创建审批/暂存 → 发布 → 归档（自动撤权并停任务）→ 临时销毁（防重复入站覆写原恢复快照；恢复后仍支持再次归档）→ 永久销毁（需高权审批且不删外部源库）」全流程治理。

### 主题 18：数据安全、脱敏与备份恢复（`data-security-backup`）
- **入口**：`/security/data-security`、`/security/dataset-access-approval`、`/governance/asset-grants`、`/governance/permission-audit`
- **操作流程**：① 维护数据集密级映射、安全字段与列脱敏策略（`HASH`/`PARTIAL`/`PHONE_MASK`/`ID_CARD_MASK`/`EMAIL_MASK`/`NULLIFY`/`REDACT`），由统一评估器跨 6 通道一致生效；② 在「敏感字段扫描」执行真实库采样识别（样例脱敏不泄原值）并一键纳管；③ 在「批量脱敏任务」核对目标表写授权后执行离线脱敏；④ 在「备份与恢复」配置定时计划并查看备份与隔离恢复演练结果。

### 主题 19：数据质量、告警清洗与血缘（`quality-security-lineage`）
- **入口**：`/governance/rules/catalog`、`/governance/rules/monitors`、`/governance/rules/runs`、`/governance/quality`、`/catalog/lineage`
- **操作流程**：① 新建或从标准一键同步质量规则（全量 SQL 核查无 `LIMIT 1000` 截断）；② 规则违规自动产生质量告警并派发工单至规则责任人，支持工单转派与整改反馈，后续复检通过后自动回写恢复时间 `recovered_at`；③ 在运行记录启动「规则驱动清洗」先预览待修样本与校验和，确认后受控事务执行并记录 `GovDataEditLog`；④ 在血缘分析页查看表/字段级影响面。

### 主题 20：BI 分析、多页大屏与导出（`metrics-bi`）
- **入口**：`/bi/screens`、`/bi/portal`、`/bi/dashboards`、`/bi/questions`、`/bi/report-factory`
- **操作流程**：① 在探索分析与仪表板构建图表并导出卡片 PDF/Excel/CSV；② 在报告工厂组合模板一键导出规范化 **Word (`.docx`)** / PDF / Excel 报告；③ 在大屏设计器使用多页模板画廊、图片素材库与**内置 36 套离线 GeoJSON 地图**（零公网依赖）快速搭屏，配置 6 类交互（触发器、转换器、定时器、高亮/选中、显示隐藏、带参切换页面）与 PC/大屏/电视自适应模式；④ 通过服务端真图渲染导出高清大屏 PDF/图片并发布至数据门户。

### 主题 21：数据服务与数据产品（`services-products`）
- **入口**：`/services/apis`、`/services/tokens`、`/catalog/data-products`
- **操作流程**：① 将已发布模型/资产封装为开放 API，配置字段范围、JSON/XML/CSV 格式、脱敏策略与限流；② 如需对外提供受控写入，须开启应用写授权 + 配置可写列白名单 + 指定 UPDATE 主键（默认关闭，且自动执行行级 `data_level` 密级守卫）；③ 发放访问令牌、通过发布前预检并在调用日志与告警中持续监控。

### 主题 22：运维监控、自定义告警与全链路审计（`operations`）
- **入口**：`/ops/overview`、`/ops/instances`、`/ops/alerts`、`/ops/backfill`、`/ops/audit-evidence`
- **操作流程**：① 在运维总览查看服务健康探测与「资源与性能监控」指标，检索任务实例执行日志；② 维护自定义阈值告警规则、目标过滤与时间窗口，追踪触发→确认→处置→自动恢复闭环；③ 历史任务失败时在「数据补数」按时间区间受控重跑；④ 在审计证据页核查全链路不可抵赖留痕。

### 主题 23：系统管理与安全策略加固（`administration`）
- **入口**：`/foundation/jdbc-drivers`、`/settings/profile`、管理端 `/admin/*`
- **操作流程**：按三员分立维护组织（对齐主数据 `dept_code`）、用户、角色菜单、JDBC 驱动与 Keycloak 口令/防爆破安全策略基线，变更后使用目标角色账号登录复核可见性与越权边界（详细三员操作见 [15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)）。

---

## 3. 采购业务域三主题驾驶舱快速上手指南

1. **全口径采购计划执行看板**（`screen-proc-plan-execution.json`）：按计划年度、采购类别与责任部门筛选，查看计划总额、已执行金额、金额执行率、按期完成率与逾期明细；多部门授权用户由服务端自动按 `IN ({{deptCodes}})` 过滤并基于分子分母实时重算加权执行率。
2. **供应商履约评价看板**（`screen-proc-supplier-performance.json`）：按评价年度、评价周期与归口部门查看按期交货率、来料质量合格率、综合履约均分及 A/B/C/D/黑名单等级结构，快速定位风险预警供方。
3. **采购合同签订进度看板**（`screen-proc-contract-progress.json`）：按合同年度、合同类型与责任部门跟踪起草→评审→会签→签订→归档各阶段分布，高亮展示超期未签合同及卡点原因。

---

## 4. 四角色完整培训计划、课程表、实操演练题与考核模板（`PG-097 / PG-116`）

> 本培训计划面向甲方业务部门、治理与研发团队、三员管理岗及机房运维团队 4 类角色，总计 **3.0 天（18 学时）**，支持分专场独立授课并配套离线实验环境。

### 4.1 四角色培训课程表与课时安排

| 专场与角色 | 目标受众 | 课时安排 | 模块与核心课程内容 | 对应帮助主题 / 参考手册 |
|---|---|---|---|---|
| **专场一：普通业务用户与领导层** | 业务部门人员、采购/财务/质量/项目专员、各级领导 | **0.5 天（3 学时）**<br>• 第 1 学时：统一登录与门户待办<br>• 第 2 学时：资产检索与自定义填报<br>• 第 3 学时：驾驶舱分析与报告导出 | 账号密码/USBKey 登录；工作台、需求反馈与消息铃铛；海量目录检索与权限申请；在线填报与 Excel/CSV 模板导入排错；采购/质量/财务驾驶舱筛选、联动下钻与 Word/PDF/Excel 导出 | `overview`、`workbench`、`data-filling`、`assets`、`metrics-bi` |
| **专场二：数据治理工程师与建模开发人员** | 信息中心数据治理、建模与 BI 开发工程师 | **1.0 天（6 学时）**<br>• 第 1–2 学时：架构规划、标准与元模型<br>• 第 3–4 学时：多源接入、编排与脚本沙箱<br>• 第 5 学时：dbt 建模与质量清洗门禁<br>• 第 6 学时：指标、大屏交互与开放 API | 多层级主题域树；标准 Excel/CSV 批量建标与附件替换审批；元模型扩展与非结构化文件资产；JDBC/API Upsert/Kafka SSL/JSONB 接入；12 组件编排、跨库围栏指引与 Python 沙箱；dbt 规范（`dim-code-design`、分子分母口径）与质量规则清洗；多页大屏 6 类交互、36 套离线地图与开放 API 发布 | `construction-planning`、`governance`、`metadata-unstructured`、`data-integration`、`data-modeling`～`visual-pipeline-sandbox`、`quality-security-lineage`、`metric-workbench`、`services-products` |
| **专场三：三员管理与数据安全管理员** | 系统管理员、安全保密员、安全审计员 | **1.0 天（6 学时）**<br>• 第 1–2 学时：BMB17 三员分立与互斥边界<br>• 第 3–4 学时：分级分类、行列脱敏与敏感扫描<br>• 第 5 学时：资产全生命周期审批与写接口管控<br>• 第 6 学时：六要素审计检索、互审与应急处置 | `sysadmin`/`authadmin`/`auditadmin`（及平台 `opadmin`）菜单隔离与审批流；Keycloak 口令与防爆破策略巡检/人工解锁；跨 6 通道统一行列脱敏策略验证；敏感字段采样扫描与批量脱敏任务；创建/归档/临时及永久销毁审批；HTTP `401/403/404/405/503/500` 六要素日志检索导出与三员互审 | `data-security-backup`、`administration`、[15-三员手册](15-three-admins-ops-and-security-manual.md) |
| **专场四：系统部署与平台运维工程师** | 机房运维、DBA 与系统保障工程师 | **0.5 天（3 学时）**<br>• 第 1 学时：鲲鹏离线部署、`imgversion.conf` 与升级回滚<br>• 第 2 学时：PG 17 增量备份与 `--restore` 隔离恢复<br>• 第 3 学时：HA/LB 巡检、监控告警与问题库排障 | ARM64 交付包核验（`verify-delivery-manifest.sh`）、`dts-upgrade-lite` / `dts-upgrade-rollback`；PG 17 `summarize_wal`、`bin/dts-backup` 全量/增量与 `--restore-check` / `--restore --target-dir` 实操；`docker-compose.ha.yml` + `dts-ha-check.sh`、`dts-dept-code-unify.sh`、`dts-mdm-migrate.sh` 及 `KB-001`～`KB-016` 常见故障定位 | `operations`、[03-部署运维手册](03-deployment-ops-backup-and-migration.md)、[16-部署问题库](16-deployment-issues-knowledge-base.md) |

### 4.2 四角色实操演练题库（现场上机考核必做）

| 题号 | 适用角色 | 实操演练任务描述 | 验收判定要点（满分 100 分，≥80 分合格） |
|---|---|---|---|
| **LAB-01** | 普通业务用户与领导层 | 使用普通业务账号登录门户，在「我的填报」导入含 1 条非法日期的 `.csv` 模板并观察校验拦截，修正后重新导入提交审核；随后打开「全口径采购计划执行看板」按本部门筛选并从报告工厂导出 1 份 `.docx` 报告。 | ① 非法日期报错精确到行且原草稿未覆写（30 分）；② 修正后成功提交（30 分）；③ 大屏仅展示授权部门数据且 Word 正常打开（40 分）。 |
| **LAB-02** | 数据治理与建模开发人员 | 新建 1 个二级主题域并上传 1 份标准 Excel 批量导入及制度附件替换申请；将 1 份 `.json` 或 CSV 离线样本采入 ODS；在建模工作台编排加工并执行 1 条全量质量规则 + 预览规则清洗；搭建含内置离线中国地图的 2 页大屏。 | ① 主题域与批量导标成功、待审附件审批前不可见（25 分）；② ODS 成功落库（25 分）；③ 质量规则精确统计违规行数且清洗预览展示校验和（25 分）；④ 离线地图无外链请求正常渲染（25 分）。 |
| **LAB-03** | 三员管理与数据安全管理员 | 三员分别使用各自独立账号协作完成：① `sysadmin` 提交 1 名测试账号角色变更并核查 `/admin/ops` Keycloak 策略回读状态；② `authadmin`/`opadmin` 审批该变更，并为测试数据集配置手机号 `PHONE_MASK` 列脱敏与行级部门过滤，再复核 1 次敏感字段扫描；③ `auditadmin` 在 `/admin/audit` 检索前两步记录及 1 次刻意触发的 `403` 越权六要素日志并导出。 | ① 三员菜单严格隔离且流程无自审（30 分）；② 普通账号在 SQL 预览与 BI 中手机号均被掩码且越权行不可见（40 分）；③ 审计员精准检索并导出六要素完整日志（30 分）。 |
| **LAB-04** | 系统部署与平台运维工程师 | 在测试环境依次执行：① `./bin/verify-delivery-manifest.sh` 校验交付包；② `./bin/dts-keycloak-apply-security-policy.sh --dry-run` 巡检策略；③ `./bin/dts-ha-check.sh --config-only` 校验 HA 配置；④ `bin/dts-backup --mode full` → `bin/dts-backup --restore-check latest` → `bin/dts-backup --restore latest --target-dir /var/tmp/drill-exam`（dry-run 计划）。 | ① 4 项脚本均以退出码 `0` 完成（60 分）；② 准确解读备份目录权限（700/600）、`app-data.tar.gz` 覆盖范围及为何 `--restore` 禁止默认指向 `/data/dts-stack`（40 分）。 |

### 4.3 现场培训签到与实操考核归档表（交付签收模板，`PG-116`）

```markdown
### DTS 数据管理平台 v2.2.5 现场培训签到与考核记录表
- 培训专场：□ 业务用户与领导  □ 数据治理与建模开发  □ 三员与数据安全  □ 系统部署与运维
- 培训时间：2026 年 __ 月 __ 日 __:__ – __:__    培训地点：________________________
- 讲师姓名：______________    培训教材版本：v2.2.5（交付文档 03 / 04 / 15 / 16）

| 序号 | 参训人姓名 | 所属部门 | 岗位/角色 | 实操演练题号 | 考核得分（≥80合格） | 满意度（1-5分） | 参训人签字 |
|---|---|---|---|---|---|---|---|
| 1 | | | | LAB-0__ | | | |
| 2 | | | | LAB-0__ | | | |

- 承建方培训负责人签字/日期：______________    甲方组织单位确认签字/盖章/日期：______________
```

---

## 5. 主数据实例文档（≥3 个正式主数据实例，`PG-099`）

### 实例 1：人员主数据（`MDM_PERSONNEL`）
- **数据来源**：上游一体化平台人员主数据接口（`MdmGatewayResource`）为主、受控 Excel 导入为辅；落库 `dts-admin`（或独立 `dts-mdm` `dts_mdm` 库）人员主数据表，并同步至 Keycloak `S10` Realm 用户属性与 `dts-dataservice` 本地只读快照。
- **核心治理规则**：员工工号唯一非空；`dept_code` 强关联组织机构主数据；人员密级严格枚举对齐 `SecurityLevelCatalog`（非密/内部/秘密/机密）；离职/禁用状态实时联动 Keycloak 禁用与令牌失效。
- **共享消费成果**：通过 `GET /openapi/mdm/v1/users` 对外提供标准 JSON 服务（含 `X-Data-As-Of` 快照时间戳），驱动全平台身份鉴权、密级清关与行级权限。

### 实例 2：组织机构/部门主数据（`MDM_ORGANIZATION`）
- **数据来源**：一体化平台组织架构树同步（`20251117-01_org_mdm_fields.xml`、`20261117_01_organization_mdm_parent_code.xml`），本地新建临时部门强制遵循 `DTS-` 前缀规范并通过 `bin/dts-dept-code-unify.sh` 保持跨服务统一。
- **核心治理规则**：`org_code` / `dept_code` 作为全仓稳定 ASCII 编码主键（严禁以中文部门名称充当跨表外键），维护 `parent_code` 上下级树关系与启用/停用状态。
- **共享消费成果**：经 `GET /openapi/mdm/v1/depts` 对外共享；在数仓财务、质量、设备、专利、项目与采购全部主题模型中作为 `resp_dept_code` 公共维度，驱动 `ScreenPublishedQueryService` 服务端多部门数据范围过滤 `IN ({{deptCodes}})`。

### 实例 3：供应商主数据（`MDM_SUPPLIER`，协同采购与质量域）
- **数据来源**：用友 ERP 合格供方名录 + 采购域线下台账补充（`ods_proc_supplier_perf`、`ods_proc_contract_progress`、`ods_quality_nonconforming`）。
- **核心治理规则**：以统一社会信用代码或院所供方唯一编码 `supplier_code` 为主键；统一清洗供应商名称空白/全角差异；履约等级（`SG-A/B/C/D/BLACKLIST`）与风险等级（`SR-NORMAL/WATCH/WARN/SUSPEND`）遵循 `dim-code-design` 稳定 ASCII 码字典；联系人电话字段标记涉敏并默认按 `PHONE_MASK` 掩码脱敏。
- **共享消费成果**：贯通采购计划执行、合同签订进度、供应商履约评价与质量不合格品四大分析主题，支撑 `PG-101` 供应商类指标与领导驾驶舱跨主题关联分析。
