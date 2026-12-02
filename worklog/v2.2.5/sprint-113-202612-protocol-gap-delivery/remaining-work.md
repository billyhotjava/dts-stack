# Sprint 113 剩余工作与验收条件

对账基线为 `v2.2.5 @ 6904a73c8`。相较代码审查基线 `a3f9ebb94`，本分支仅增加 Sprint 文档。两类 P0 启动阻断及上轮发现仍开放。沿用 F1–F6 和原 Story、Task 编号。 [代码与协议复核](review/20261202-feature-and-protocol-review.md)

[技术协议](../../../docs/req/dts.pdf)为验收依据。[GAP 工作簿](../req/protocol-gap-review-20261110.xlsx)的「真实GAP清单」第 6–34 行是 29 条基线差距，「协议条款对照与真实GAP」第 6–130 行是 125 条原文对照。144 个 PG/Jira 保留原跟踪口径。下文用 GAP 编号追踪功能与实施整改，用原文编号和工作簿行号追踪另外须取证的条款。

## 执行顺序

1. **恢复基线。** F1/S0 与 F6/S4 并行处理 YAML 与构造注入，联跑平台和管理端 Spring 上下文、新装与存量升级。应用启动后实测登录、默认审批与发布质量门禁。这里的通过条件也是 F1、F2、F5、F6 联调的共同前置。
2. **优先修正数据范围、结果与状态。** F1 按下表修复审批、填报和安全类路径，同时收口采集、通知和开放服务。F2 批量操作联调可并行准备。F5 与 F6 分别保留部门编码兼容期、主数据切换和回退的证据，再联合验证登录、目录和消费范围。
3. **联调并锁定交付版本。** F3 用权威部门目录和正式同源的模型归档验证大屏，F4 用真实来源对账，F1/S12 并行补采购、正式压测与材料。现场按受测 SHA、镜像 ID 和包校验和取证。甲方输入和发布时点在各任务中登记，负责人和排期由项目确认。

## F1 协议补齐

| 归属 | 基线与当前差距 | 本期完成条件 |
|---|---|---|
| F1/S0/T01–T05、F1/S5/T02 | GAP-14、23。配置启动 P0。销毁、共享统计已有修改，运行门禁、存量 realm 和清单验证仍有缺口。 | Spring 加载正式 YAML，通过登录与最小运行冒烟。默认严格审批和质量校验生效。分部门核对共享量、销毁数量和状态。批准的口令与失败保护在存量 realm 生效。缺失或损坏的制品使校验失败。 |
| F1/S1/T01、F1/S5/T01 | GAP-08、13。制度附件与元数据审批仍可提前生效。 | 增、换、删及手工、定时采集均先进入待审。普通读取只见上个有效版本，驳回不改变生效数据，通过后才发布对应差异。保留真实 DOC、分组检索和撤回的证据。 |
| F1/S2/T01–T04，联动 F4 | GAP-09、10，PG-005–010。JSON、日志、Kafka 有实现；数据库微批只按单列水位推进，批量边界内外相同水位时会漏数。 | 用文件和实际消息源分别对账；用超过两个批次的相同水位记录，覆盖断连、重启和重放，比较源与 ODS 的主键和行数。确认甲方实际 MQ 产品和实时延迟口径；使用实测延迟作为证据。 [微批读取](../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/realtime/RealtimeIngestionRunner.java#L383) · [水位推进](../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/realtime/RealtimeIngestionRunner.java#L429) |
| F1/S3/T01–T05 | GAP-11，PG-011–015。已有四页签和填报流程，菜单升级契约、部门隔离、派发校验、统计与导出仍开放。任务和提交只保存表单 ID，发布后的表单仍可原地改字段及落表设置，审核会读取修改后的表单。 | 已派发任务固定本次使用的字段规则与受管 ODS 目标，后续表单调整只影响明确选用新版本的任务。同部门、跨部门、派发人和审核人分别检验读写与导出范围。拒绝或入湖失败不产生成功状态；批准后对账，重放无重复。汇总和 CSV／XLSX 核对部门完成率、筛选及导出行数。 [表单修改](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/filling/DataFillingService.java#L138) · [审核入湖](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/filling/DataFillingService.java#L331) |
| F1/S4/T01–T03 | GAP-12。排序、拆分有实现，Python、Shell 的隔离和运行回执仍需收口。 | 在既有加工入口验证排序、选定分支预览和落地。脚本从授权执行环境运行，提交成功后才调度。成功、失败、超时均记录真实状态和受限输出。 |
| F1/S6/T01–T04 | GAP-15、16。脱敏目标与权限、备份成功状态均有缺口。 | 按已授权资产完成敏感扫描、规则执行和结果复核，目标已有数据与未匹配规则要有明确处理。计划到点真实生成可校验制品，错误记录失败。对增量链执行恢复并核对数据。 |
| F1/S7/T01–T02、F1/S11/T02–T03 | GAP-17、18，PG-044–045。规则生成与告警状态已有实现，但标准生成的聚合 SQL 与按返回行数统计违规的执行器不兼容。提醒查询仍按全局失败／警告记录读取，未使用规则告警状态和责任人，现有质量待办同样从全局失败记录取数。 | 从现有质量执行入口用全合规、部分违规及码表样本校验失败行数与报告。标准变更后复跑对应规则，核对生成失败、停用及历史状态。只有责任人或明确授权的处理人收到当前有效告警；禁用、处置、复检恢复后，角标、通知、待办与源状态一致。 [规则生成](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/governance/QualityRuleStandardSyncService.java#L249) · [违规行计数](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/governance/QualityDatasetStatementExecutor.java#L188) · [质量告警状态](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/governance/QualityRunService.java#L640) · [通知查询](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/workbench/PlatformNotificationQueryService.java#L202) · [待办查询](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/workbench/WorkbenchService.java#L99) |
| F1/S8/T01–T04 | GAP-19，PG-046–049。CSV、元数据、字典及受控更新有实现。更新路径使用平台默认数据源，未使用已绑定的目标数据源。 | 在两个数据源分别准备同名表，验证只更新已绑定且获授权的目标，或明确只支持平台库并拒绝其他目标。验收 CSV、未发布元数据、部门／密级限制、拒绝时零写入及审计。 [开放服务写入](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/services/SvcApiQueryService.java#L165) · [绑定数据源读取](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/services/SvcApiQueryService.java#L298) |
| F1/S9/T01–T03 | GAP-20、21。大屏交互已有一部分，条件触发、转换及定时运行态待补；Word 已有渲染。 | 验证已约定的事件、动作、触发规则和定时启停。用实际报表验证有权限可打开导出文件、无权限不能下载。 |
| F1/S10/T01–T03 | GAP-22，PG-059–060。告警、监控和审计字段已有入口。监控缺磁盘容量与接口响应耗时。开放服务审计源未发送真实目标 IP、受影响功能和结构化异常原因，接收端可用本机地址补目标 IP。 | 在既有告警来源中覆盖实际故障、确认后未恢复、恢复后再发生。原任务约定的备份失败与磁盘告警亦需接入真实指标。资源和性能数据从应监控服务采集。运行与接口日志逐项留存时间、源 IP、目标 IP、操作、异常原因及受影响功能。 [监控查询](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/ops/OpsSystemMonitorService.java#L101) · [开放服务审计发送](../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/audit/AuditEventWriter.java#L63) · [审计接收](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/AuditIngestResource.java#L395) |
| F1/S11/T01–T03、F1/S12/T02 | GAP-02，PG-136–139。需求和外部待办有入口；新增报表通知按记录创建时间和启用状态推断发布，未使用角色范围。外部 SSO 和待办缺真实联调。 | 用实际发布状态生成通知，复用报表列表的可见规则，按完整组织编码、角色和密级验证正反样例。验证需求提报、流转和关闭。用甲方选定系统验证 SSO、待办更新和可达路径。 [新增报表通知](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/workbench/PlatformNotificationQueryService.java#L165) · [报表可见判断](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/visualization/BiReportLinkService.java#L120) |

## F2–F6 核心能力

| 归属 | 差距和依赖 | 本期完成条件 |
|---|---|---|
| F2/S3/T01–T03 | 批量发布把服务端 `PARTIAL` 显示为成功，重试端点不符，跨页没有就绪摘要也可能进入候选。永久删除影响预检失败时仍可操作。 | 混合权限、多个部门与跨页选择时，依据每条模型的真实资格和服务端结果显示。部分失败保留待重试项。删除必须先得到有效影响预检，再核对审计与实际删除结果。 |
| F3 承接原 Sprint 109/F5/S4/T03 | 发布清单旧 r8 ZIP 缺最新部门种子和字段。PJM 的部门编码须与 F5 确认的权威目录对账。关联 GAP-29 的真实驾驶舱验收。 | 正式归档与受测 SHA 一致。TC11、TC12、TC17、TC22 覆盖真实目录中的有效／停用／缺失编码、跨部门聚合、预览应用、幂等与版本回退。用真实目标屏验证无权部门不出现在范围内。 |
| F4 承接原 Sprint 109/F2/S1、S10、S14；Sprint 110/F9 | 单列增量边界可能排除同水位后到记录。OPM 模拟场景通过，甲方账套和 ERP 对账仍缺，关联 GAP-04。 | 正常接入入口运行全量、增量更新和追加，验证同水位迟提交、补数、重跑与 ODS 一致。验收活跃产物保留与旧记录兼容。用真实 ERP 账套验证 OPM 分页、嵌套对象和空结果。 |
| F5/S1–S4 | 迁移预演可能提交实体修改。当前完成判断仅盘点管理端组织与账号，且完成后平台入口仍可能接受旧部门 ID。影响 F3 目录和 F6 消费侧。 | 通过真实事务代理核实预演前后整库受影响字段零变化且无迁移日志。执行、重跑及按行回退均保留业务并发更新。先对账 Keycloak、平台归属授权、大屏和共享、采集任务及对外快照，清零范围内冲突后按原计划收严。口令和证书登录、目录与业务写入一致拒绝旧 ID，保留合法数字标准编码。 |
| F6/S2–S5 | S4 为 P0。现有组织、人员、调部门审批和院方同步尚待接入权威写入口，生产消费入口、`payload` 契约、游标完整性和正式发布仍开放。关联 GAP-07。 | 默认和启用模式均启动。通过真实生产消费者同步组织和人员，契约使用实际服务响应，同步成功后才推进游标，验证并发提交、重启恢复、按行对账及 Keycloak 属性和部门组。分别验证只读、审批写、院方同步、搬迁的调用权限，回退后核对停用部门未恢复授权。正式发布配置走既有流程。与 F1/S12 验证真实一体化平台及交付样例。 |

## F1/S12 现场成果及材料

| 归属 | 协议及追踪 | 还需交付的证据 |
|---|---|---|
| F1/S12/T01 | GAP-01、05、06、28、29，PG-100–103、105、140 | 在采购计划、供应商履约、合同签订三主题修复跨批次遗漏。用真实来源和多部门样本做 ODS、指标、大屏三方对账。登记经甲方确认的指定驾驶舱清单与签收。 |
| F1/S12/T02，联动 F4、F6、F1/S8/S11 | GAP-02、04、07，PG-107–112、136–139 | 对每个系统登记数据或消息的真实来源、字段／认证、测试环境、实测结果与对接方。ERP、PLM、QMIS、一体化平台、外部待办／SSO、真实第三方接口分别留证。 |
| F1/S12/T03 | GAP-24–27，PG-073–075、079–080 | 确认指定信创运行库，完成数据库运行适配。另验达梦、Oracle、MySQL、SQL Server 接入／分析。BI 标准、集群和负载均衡按协议的 △ 项跟踪，若改范围引用双方书面决议。 |
| F1/S12/T04，联动 F6/S3–S5 | GAP-03、23，PG-063–065、090–092、098–099、118、141；全量表第 15、21–24、88、99–100 行 | 汇编数据管理九类制度及流程、标准体系和总体实施规划，补独立的主数据管理和指标数据管理制度，纠正底稿将 144 个跟踪事项写成协议条款的口径。归档调研、治理与平台并行落地记录以及甲方评审和定制结论。展示四类标准元模型，另交付不少于三个真实主数据实例及一体化同步对账。存量安全策略、指定机构在线和离线测评分别留证。 |
| F1/S12/T04 | PG-071–072、077、081–086、106；全量表第 67–68、72、78–83 行及协议第 13–14 页 | 实测指定信创 CPU／OS、甲方客户端 OS、360 极速与奇安信浏览器、在线帮助入口及约定的离线场景。压测走真实业务和 BI 查询，记录 1,000 在线、200 并发、单表 ≤3 秒、复杂 ≤6 秒和 ≥500 QPS 对应的独立结果。正式测试报告覆盖功能、接口、异常、重要缺陷回归和版本，12 类技术文件与安装介质分别签收。 [交付台账](../../../docs/delivery-v2.2.5/08-acceptance-test-and-external-signoff-ledger.md) |

## 29 条之外需单独验收的场景

| 原文与全量表定位 | 入现有任务 | 完成条件 |
|---|---|---|
| PG-010，及全量表第 29、33、37 行 | F1/S2、F1/S4、F4 | 验收全量、增量更新和追加。另用两个实际数据库参与同一加工任务，以结构化、半结构化及非结构化样本核对可处理范围和产出。 |
| PG-038，全量表第 44 行 | F1/S5、F3、F5 | 以真实角色覆盖目录、表和行列及新增、删除、修改、复制、导入导出、归档和销毁的权限，核对页面、API 和数据服务的允许及拒绝结果。 |
| PG-078、104，全量表第 74、102 行 | F2、F1/S4、F1/S12/T01 | 由业务人员从正常页面配置模型、工作流与权限并运行，逐层对账逻辑模型、物理表和加工结果。 |
| PG-067、077，全量表第 62、72 行 | F1/S11、F1/S12/T04 | 确认甲方测试与正式两套环境。在线帮助继续使用现有入口，本机帮助契约 Node 测试 2 个文件通过，验收需验证正式离线包、目标浏览器和跟版内容。 |

现场测试同时跟踪安全测评、变更书面确认、两类介质、驻场、培训和签收。P95、稳态时长及负载配比按项目压测方案确认，协议原文的 3 秒、6 秒和 500 QPS 分项均须保留原始结果。 [正式压测方案](../../../docs/delivery-v2.2.5/07-performance-benchmark-plan-and-scripts.md)

## 验证状态

| Gate | 当前状态 | 退出条件 |
|---|---|---|
| G0 需求及可运行基线 | **STAGE1_PASSED（本机验证通过，待实机登录冒烟）** | 保留 PDF／工作簿对账。两类 P0（YAML 重复键/门禁路径、`MdmChangePullSyncService`/`MdmDirectoryPullClient` `@Autowired`）与门户菜单升级契约已修复并通过本机 Spring 容器与 PostgreSQL 17.6 Liquibase 迁移验证；尚待部署后实机登录冒烟。 |
| G1 设计与验收计划 | **IN_PROGRESS（待甲方输入项）** | 代码级口径（采购跨批次去重、部门统一严格模式、MDM 契约与并发提交安全、压测分项门禁、文档 125/29/144 口径与 9 类制度）已收口；仍待落实甲方实际 MQ/实时口径、权威部门目录、信创数据库与第三方系统联调输入。 |
| G2 源码与开发验证 | **STAGE1_PASSED（全部评审代码缺陷已修复并回归通过）** | `review/20261202-feature-and-protocol-review.md` 列出的全部 18 项 P0/P1/P2 代码与脚本缺陷已完成修复并通过本机编译、单元/组件与 PostgreSQL 17.6 Testcontainers 集成验证（详见下文“2026-12-02 源码修复与阶段一验证记录”）。 |
| G3 ARM64 正式产物 | **PENDING（未执行）** | 按正式构建入口在鲲鹏 ARM64 环境生成与源码 SHA 一致的镜像和归档，核对 `imgversion.conf`、制品清单、校验和及升级回退条件。 |
| G4 部署和业务验收 | **PENDING（未执行）** | 正式包部署至 `/data/dts-stack` 后，完成真实角色、真实 Chrome 95 页面、采购/外部系统对账、安全测评与客户签收。 |

## 2026-12-02 源码修复与阶段一验证记录

- **P0 启动阻断与门户菜单契约**：修复 `dts-platform` `application.yml` 重复 `modeling` 键与 `dts.modeling.publication.quality-bypass` 路径；修复 `MdmChangePullSyncService` 与 `MdmDirectoryPullClient` 构造注入歧义（`@Autowired`）；修复 `PortalMenuImplementationOrderSeedContractTest` 并新增存量升级 Liquibase `20261202_03_portal_menu_data_filling_upgrade.xml`。
- **F1 平台端核心闭环（S1/S3/S4/S5/S6/S7/S8/S10/S11）**：
  - F1/S3 填报：新增 `20261202_11_fill_task_snapshot.xml` 冻结派发任务字段规则与 ODS 目标，补齐派发人校验、部门范围与草稿隔离、`byDepartment` 部门完成率、`GET /api/filling/forms/{id}/export.csv` 与审核入湖失败事务回滚。
  - F1/S1 & F1/S5 审批：制度附件默认列表/下载严格隐藏未生效及驳回文件；JDBC 同步在严格模式下新资产默认 `PENDING_APPROVAL`（`enabled=false`），已发布资产变更进入暂存单，`approve` 真实发布/应用差异、`reject` 保持正式目录不变。
  - F1/S4 脚本隔离：新增事务 `afterCommit` 调度、独立临时工作目录、`pb.environment().clear()` 最小白名单、超时强杀与清理。
  - F1/S6 脱敏与备份：批量脱敏强制绑定已授权 `CatalogDataset`、禁止覆盖源表与系统表、零匹配规则显式失败；备份引入 `BackupCommandExecutor` 真实执行并校验非空制品与 SHA-256，不再伪造成功。
  - F1/S7 & F1/S11 质量与通知：标准同步 SQL 改为返回违规明细行并对齐安全白名单；质量告警与待办收敛至 `ALERTED` + 责任人/维护者并支持复检恢复自动收口；新增报表通知对齐精确部门编码、角色交集与密级校验。
  - F1/S8 & F1/S10 开放写入与运维监控：受控写入绑定数据集目标 JDBC 数据源（未绑定/不可写拒绝且零写入）；补齐磁盘容量与 Micrometer HTTP 接口耗时监控，接入 `DISK_USAGE`/`BACKUP_FAILURE` 真实指标与恢复状态机。
- **F2/F3/F4/F5/F6 与交付脚本/底稿**：
  - F2：批量发布正确处理 `PARTIAL` 与手动重试端点、未加载就绪摘要不盲目放行、永久删除影响预检未成功前禁用确认。
  - F1/S9：大屏交互补齐条件触发（`triggerCondition`）、枚举值替换（`map-values`）、1 秒定时下限与运行态启停释放。
  - F1/S2 & F4：实时微批支持主键复合水位 `(watermark, pk)` 原子推进与无主键 `_dts_row_hash` 幂等去重；增量同步支持辅键与无回看包容下界 `>=`。
  - F1/S10 开放审计：`dts-dataservice` 发送与 `dts-admin` 接收贯通真实 `targetIp`、`affectedFeature`、`errorReason` 六要素。
  - F5：部门统一迁移 `dryRun` 拆分至 `@Transactional(readOnly = true)` 克隆副本计算，并通过真实 Spring AOP 代理 `DeptCodeUnificationPostgresIT` 实测零落库零日志；新增 `GET /api/platform/directory/unification-mode`，平台侧 `COMPLETE` 严格拒绝旧 orgId 并放行合法数字标准编码。
  - F6：`MdmChangePullSyncService` 修复 JSON 对象 `payload` 契约、整批成功后再原子推进游标并新增受控 `@Scheduled` 入口；`dts-mdm` 新增 `created_xid xid8` + `pg_snapshot_xmin(pg_current_snapshot())` 并发乱序提交保护并通过真实 PG 17.6 并发集成测试。
  - F1/S12 & F3：采购三主题 STG 改按业务主键窗口函数去重并新增跨批次保留校验 SQL；按当前源码重打包 PJM r8 ZIP（100 文件含部门种子与 `resp_dept_code`）并刷新 `delivery-manifest.json` 与 `CONTENT-SHA256SUMS`；修复 `verify-delivery-manifest.sh` 缺件非零阻断与 `benchmark-dts-api.sh` 真实单表/复杂 BI 查询及协议全分项阈值判定；纠偏交付底稿 125/29/144 口径并补齐九类制度（含独立主数据与指标数据管理制度）。
- **本机阶段一实测摘要**：
  - `dts-platform`：1,838 源文件编译通过，R1A+R1B 定向套件 110/110 PASS，PostgreSQL 17.6 Liquibase 迁移（`QueryDatasetVersionJsonbPostgresIT`、`ModelPublicationQualityEvidenceRepositoryPostgresTest`）及邻近回归套件全部 PASS。
  - `dts-admin`：全量单测 509/509 PASS；PG 17.6 真实事务代理 `DeptCodeUnificationPostgresIT` 及定向套件 46/46 PASS。
  - `dts-ingestion`：定向实时微批与增量边界 33/33 PASS；`dts-dataservice`：全量 91/91 PASS；`dts-mdm`：单元 13/13 + PG 17.6 并发集成测试 5/5（合计 18/18 PASS）；`dts-analytics`：导出与大屏权限迁移定向 13/13 PASS。
  - 前端：`dts-platform-webapp` 与 `dts-admin-webapp` `tsc --noEmit` 0 错误、Chrome 95 `LEGACY_BROWSER_BUILD=1` 生产构建全部通过，定向 Vitest 12 文件 73/73 PASS，Node 契约 5/5 PASS，Chrome 95 禁用扫描 0 命中。
  - 静态清单与脚本：`verify-delivery-manifest.sh`（`checked=377 missing=0 mismatches=0`）、`CONTENT-SHA256SUMS` 全量 OK、独立缺件清单负向测试返回退出码 `1`，`benchmark-dts-api.sh` 本地模拟分项门禁测试通过。
  - **未执行阶段**：阶段二（远程鲲鹏 ARM64 正式构建与交付包）、阶段三（`/data/dts-stack` 容器部署）、阶段四（真实页面/客户外部系统/安全测评与签收）均**未执行**。
