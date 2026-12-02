# Sprint 113 代码与技术协议复核（一轮历史快照 · `a3f9ebb94`）

> 这是首次评审快照（基线 `a3f9ebb94`，所列 18 项 P0/P1/P2 问题已于 `f47a5f25e`–`4f6238c41` 完成修复）。最新 2026-12-02 全量 45 条 GAP 二轮复核（基线 `4f6238c41`）见 [20261202-v2-gap-review-4f6238c41.md](20261202-v2-gap-review-4f6238c41.md)，后续执行计划见 [Sprint 113 剩余工作](../remaining-work.md)。

审查基线为 `v2.2.5 @ a3f9ebb94cb38c0a4c0d1870ff7544883b8e1921`，分支起点为 `fbd17d995`。本轮审阅 `e4ef1953a`、`d4620cc7e`、`b8cfa24a8` 和 `a3f9ebb94` 中的实现与交付资产。F1–F6 均有提交，平台启动和关键业务链路仍有阻断。四阶段验收尚未通过。[Sprint 113 合并范围](../README.md)

[技术协议](../../../../docs/req/dts.pdf)共 18 页。[GAP 工作簿](../../req/protocol-gap-review-20261202.xlsx)保留本次评审使用的基线 GAP 编号和行号。本记录的工作簿基线为 2026-12-01、`v2.2.4 @ f379dff58`，包含 125 条原文、29 条基线 GAP 和 144 项 Jira 跟踪。下表“行”指工作簿「真实GAP清单」的实际行号。评审逐页核对了协议，按 29 条基线 GAP 登记当前证据及开放项。此记录保留原 Excel 和 Jira 的历史状态。

## 代码发现

P0 阻断启动。P1 涉及业务正确性、访问控制或交付可用性。P2 需要补足边界行为或验收覆盖。

| 优先级 | 范围 | 已确认的问题与回归条件 |
|---|---|---|
| **P0** | F1/S0 平台启动及默认门禁 | `dts.platform` 中重复定义 `modeling`。以当前文件运行 Spring Boot `YamlPropertySourceLoader` 得到 `DuplicateKeyException`。新增质量开关的 YAML 路径也与消费路径 `dts.modeling.publication.quality-bypass` 不一致。合并键后应以正式配置启动，并确认默认质量门禁实际生效。[应用配置](../../../../source/dts-platform/src/main/resources/config/application.yml#L507) · [质量门禁](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelPublicationQualityReconciler.java#L29) |
| **P0** | F6/S4 既有服务启动 | `MdmChangePullSyncService`、`MdmDirectoryPullClient` 都有两个有参构造器，Spring 无法选定注入构造器。最小 Spring 容器分别复现 `No default constructor found`。关闭主数据切换开关仍会扫描这两个组件。需验证默认配置、启用配置均可启动。[管理端组件](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/openmdm/MdmChangePullSyncService.java#L41) · [平台组件](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/directory/MdmDirectoryPullClient.java#L36) |
| **P1** | F1/S3 填报 · GAP-11 | 汇总、记录和 XLSX 导出没有按账号及部门收敛数据范围，记录可包含草稿原文。暂存、提交及导入没有检查调用人是否为任务派发对象。部门完成率、条件检索与 CSV 导出也未齐备。按同部门、跨部门、审批人角色验证读写与导出范围。[填报接口](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/DataFillingResource.java#L114) · [提交校验](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/filling/DataFillingService.java#L257) · [汇总](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/filling/DataFillingService.java#L365) |
| **P1** | F1/S1、S5 审批 · GAP-08、13 | 制度文件待审状态已保存，普通列表与下载仍可以读取待审或驳回附件。JDBC 元数据同步在正式目录落库后才创建审批记录，审批通过也不会发布该批实际差异。应覆盖手工和调度采集、审批前不可见、驳回后保持原版本、通过后发布。[制度附件](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/DataStandardAttachmentService.java#L200) · [同步入口](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/CatalogSyncResource.java#L287) · [元数据审批](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/catalog/MetadataStagingApprovalService.java#L139) |
| **P1** | F1/S6 备份 · GAP-16 | 定时和手工触发均调用 `triggerPlan`。该方法生成制品路径并登记 `SUCCESS`，没有执行备份或校验制品。按实际备份执行、增量链、校验及恢复结果验证成功状态。[调度器](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/security/backup/SecurityBackupScheduler.java#L55) · [备份服务](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/security/backup/SecurityBackupService.java#L108) |
| **P1** | F1/S6 脱敏 · GAP-15 | 执行使用独立于数据集授权的物理表配置，覆盖模式可能清空现有目标。未匹配规则的字段可能原样写入却报告成功。需绑定获授权的数据集与物理表，明确目标写入边界，并核验脱敏结果。[脱敏服务](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/security/BatchMaskingJobService.java#L125) |
| **P1** | F1/S4 脚本 · GAP-12 | Python、Shell 直接运行在平台服务进程所在的运行环境，当前只见超时和输出控制，缺少隔离执行边界。执行记录尚在事务内时即启动异步任务，也可能出现任务读取不到记录而无结果。需覆盖执行隔离和提交后的启动、失败与清理。[运行入口](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/development/ScriptStudioService.java#L201) · [执行器](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/development/ScriptStudioService.java#L334) |
| **P1** | F2 模型批量发布 | 前端把后端 `PARTIAL` 显示为“已发布”并取消勾选，重试也调用普通发布端点。批量操作应保留部分失败和可重试项，按候选版本状态调用对应端点。[批量操作弹窗](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchBatchModal.tsx#L173) · [后端发布](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/CandidatePublicationCoordinator.java#L35) |
| **P1** | F3 PJM 模型与大屏交付 | 清单引用的 r8 ZIP 与自身哈希一致，但解包后无部门编码种子，DWS 中无新部门编码字段。当前源码包含两者。PJM 测试验证 seed 内部一致性，尚未核对权威目录中编码的实际状态。需从目标 SHA 出包，对照权威部门目录及真实目标屏。[发布清单](../../../v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json#L5) · [PJM 映射测试](../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/tests/test_pjm_dept_code_mapping_valid.sql#L5) |
| **P1** | F5 部门编码迁移 | `dryRun` 在写事务内修改 JPA 托管实体，生产入口提交时可能落库且无迁移台账。现有 IT 手工构造服务并在断言前清空持久化上下文，未验证生产提交边界。迁移 `COMPLETE` 后平台会话与目录校验仍按兼容模式接受旧 ID。通过生产服务代理验证预演零写入、迁移回退及完成后严格校验。[迁移实现](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/dept/DeptCodeUnificationService.java#L181) · [现有 IT](../../../../source/dts-admin/src/test/java/com/yuzhi/dts/admin/service/dept/DeptCodeUnificationPostgresIT.java#L93) · [部门校验](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/security/CurrentUserDeptResolver.java#L119) |
| **P1** | F6 主数据消费切换 | `pullOnce` 和 `fetchCanonicalDepartments` 只有测试调用。管理端读取 `payloadJson`，服务端实际返回对象 `payload`，导致人员变更被跳过且游标仍可推进。还需验证并发事务提交顺序下的游标完整性。独立服务的正式镜像、Compose 和消费连通仍待完成。[管理端消费者](../../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/openmdm/MdmChangePullSyncService.java#L113) · [服务端变更契约](../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/web/OpenMdmChangesResponse.java#L19) · [发布草案](../features/F6-独立主数据模块/assets/formal-release-config-draft.md) |
| **P1** | F1/S12 采购域 · GAP-01、05、06、28、29 | 采购计划、供应商履约和合同进展的 STG 都只读取全表最后一个批次，ODS 同时支持多个来源。两个部门各落一批时，较早批次可能整体消失。等价 SQL 样例中 100 和 200 只汇总到 200。需确认快照与增量口径，用多来源、跨部门和补跑数据对账。[采购计划 STG](../../../v2.2.4/s10/datagovernance/03-modeling/procurement/dbt/models/stg/stg_proc_purchase_plan.sql#L3) |
| **P1** | F1/S0、S12 交付验收脚本 | 清单验证遇缺失文件会跳过。仅含缺件声明的独立临时清单实测退出码为 0。BI 压测场景只请求大屏列表和元数据，复杂查询阈值也未参与判定。应验证缺件阻断，并对真实单表、复杂 BI 查询及持续混合负载分别取证。[清单脚本](../../../../bin/verify-delivery-manifest.sh#L17) · [BI 场景](../../../../docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh#L182) · [阈值判定](../../../../docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh#L291) |
| **P1** | F1/S3 门户菜单投放 | 门户菜单种子变更后的哈希与迁移契约不匹配，最新分支 admin 定向回归实测失败。需核对新装与存量升级后的菜单及角色权限。[菜单迁移契约测试](../../../../source/dts-admin/src/test/java/com/yuzhi/dts/admin/service/PortalMenuImplementationOrderSeedContractTest.java#L97) |
| **P2** | F2 批量删除 | 删除影响预检未完成或失败时，仍可确认永久删除。应在预检成功并展示关联任务与运行记录范围后开放确认。[删除确认](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchBatchModal.tsx#L271) |
| **P2** | F4 增量边界 | 时区归一与非回退比较有定向测试。生产入口构建下界时未传辅键，无回看配置时会排除等于已提交水位的后到行。需在实际采集路径以同水位迟提交、重跑和补数对账验证。[增量读取](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalSyncService.java#L87) |
| **P2** | F1/S9 大屏交互 · GAP-20 | 已有事件与部分转换动作。相对任务验收条件，还缺条件触发、枚举替换和定时启停，当前定时间隔下限为 5 秒。以真实大屏运行态走查配置和触发结果。[交互类型](../../../../source/dts-platform-webapp/src/analytics/pages/screens/types.ts#L80) · [运行态](../../../../source/dts-platform-webapp/src/analytics/pages/screens/renderers/InteractionLayer.tsx#L477) |

## 29 条真实 GAP 逐项对账

“待验”表示有对应源码、配置或文档证据，仍待集成或正式验收。“缺口”表示本轮确认存在未闭环行为。“现场”表示需要真实接口、数据、环境或外部材料。采购域和门户等条款包含多类证据，保留各自的验收条件。

| GAP | 行 | PDF 条款／页 | 承接 | 当前结论与未完成项 |
|---|---:|---|---|---|
| 01 | 6 | 2.1／2 | F1/S12 | **缺口、现场**。采购三主题有模型和大屏资产，待修复跨批次取数、使用真实数据并签收全口径成果（PG-140）。 |
| 02 | 7 | 2.1.1-2／2 | F1/S11、S12 | **待验、现场**。已有需求反馈、通知和外部待办接口。验证新增报表面向授权受众的通知与需求流转，真实 SSO 和外部待办集成仍开放（PG-136–139）。 |
| 03 | 8 | 2.3.1.1-2／3–4 | F1/S12、F6 | **待验、现场**。已有标准与实施底稿。采购及供应商标准、主数据与元数据标准、模型开发规范需汇编、正式审签（PG-092）。 |
| 04 | 9 | 2.3.1.2-1／4 | F1/S12、F4 | **现场**。用友 OPM 有本机模拟证据，待甲方 ERP 真实账套、PLM 接口、QMIS 直连，及生产数据对账（PG-107–110）。 |
| 05 | 10 | 2.3.1.2-2／4 | F1/S12 | **缺口、现场**。采购计划、采购合同和供应商已有治理资产及模板，待修复跨批次取数、对接真实数据并完成交付评审（PG-140）。 |
| 06 | 11 | 2.3.1.2-3／4 | F1/S12 | **缺口、现场**。已提交采购计划执行、供应商履约、合同签订进度相关资产，仍需多来源对账、全口径统计与现场大屏验收（PG-105）。 |
| 07 | 12 | 2.3.1.2-4／4 | F1/S12、F6 | **现场**。待实测一体化平台组织和人员拉取，以及数据服务对真实第三方应用的授权、联通和结果；独立 MDM 切换仍有代码缺口（PG-111–112）。 |
| 08 | 13 | 2.3.2.1-2／5 | F1/S1 | **缺口**。附件审批状态和入口已加入，普通读下载仍可见待审或驳回文件。补齐增、换、删审批及 DOC 文件路径验证（PG-002–004）。 |
| 09 | 14 | 2.3.2.2-1／5 | F1/S2 | **待验**。已有 JSON、日志解析和 Kafka 采集实现；待正常入口完整运行、位点恢复、错误数据与 ODS 对账（PG-005–007）。 |
| 10 | 15 | 2.3.2.2-2／5 | F1/S2、F4 | **待验**。已有 Kafka 与数据库微批及位点；待真实源测试延迟、重启恢复、重复与漏数（PG-008–009）。 |
| 11 | 16 | 2.3.2.2-4／6 | F1/S3 | **缺口**。填报入口、表单、任务和提交已实现部分能力。部门隔离、分派校验、部门汇总及完整导出待补（PG-011–015）。 |
| 12 | 17 | 2.3.2.2-6／6 | F1/S4 | **缺口**。排序、拆分与真实执行路径已出现。脚本执行隔离与任务状态待修，需验收拆分的分支输出／预览与实际执行结果（PG-016–028）。 |
| 13 | 18 | 2.3.2.4-4／7 | F1/S5 | **缺口**。同步先写正式目录，后置审批未发布暂存差异（PG-032）。 |
| 14 | 19 | 2.3.2.4-5／7 | F1/S0、S5 | **缺口、待验**。共享量及销毁统计已改，需核对部门统计和真实生命周期。修复启动配置后确认严格审批和质量门禁（PG-033–036）。 |
| 15 | 20 | 2.3.2.5-2／7 | F1/S6 | **缺口**。敏感规则、扫描和批量脱敏已有入口，授权范围、结果完整性和目标覆盖行为需修复并复核（PG-039–040）。 |
| 16 | 21 | 2.3.2.5-3／8 | F1/S6 | **缺口**。已有 PG17 增量脚本和备份计划，定时与手工入口记录虚假成功，待真实计划执行、增量和恢复演练（PG-041–043）。 |
| 17 | 22 | 2.3.2.6-1／8 | F1/S7 | **待验**。已有按标准生成规则和版本同步实现，待用标准变更、停用及失败场景验证规则的一致性（PG-044）。 |
| 18 | 23 | 2.3.2.6-2／8 | F1/S7、S11 | **待验**。已有基于质量运行状态的提醒，待验证指定责任人可见、非责任人隔离及真实告警处置（PG-045）。 |
| 19 | 24 | 2.3.2.7-2／8 | F1/S8 | **待验**。CSV、元数据、字典和受控写入已有实现；待正式路径验证授权、范围及第三方调用（PG-046–049）。 |
| 20 | 25 | 2.3.2.8-3／9 | F1/S9 | **缺口**。已有部分大屏交互，条件触发、转换及定时运行态仍需按任务补齐和走查（PG-050–055）。 |
| 21 | 26 | 2.3.2.8-6／9 | F1/S9 | **待验**。已有 Word 渲染及导出代码和原定向测试记录；待实际报表样本验证下载、打开和权限（PG-057–058）。 |
| 22 | 27 | 2.3.2.9-1／9–10 | F1/S10 | **待验**。已有告警规则、处置、资源性能监控和审计字段。需以正式环境验证指标覆盖及运行日志、接口日志六要素（PG-059–060）。 |
| 23 | 28 | 2.3.2.10-1／10 | F1/S0、S12 | **待验、现场**。口令策略、防爆破已进 realm 和配置脚本。存量 realm 实测、控制项证据与指定机构离线／在线及整改复测材料仍开放（PG-061–065）。 |
| 24 | 29 | 2.3.3.2-3／11 | F1/S12 | **现场**。分别取证服务端适配通过安全测评的信创运行库，以及达梦、Oracle、MySQL、SQL Server 的接入与分析（PG-073–074，★）。 |
| 25 | 30 | 2.3.3.3-1／11 | F1/S12 | **现场**。待甲方明确认可的 BI 标准与验证证据（PG-075，△）。 |
| 26 | 31 | 2.3.3.3-6／11–12 | F1/S12 | **现场**。尚无按协议完成的多节点集群部署和故障切换验证（PG-079，△）。 |
| 27 | 32 | 2.3.3.3-7／12 | F1/S12 | **现场**。尚无多实例负载均衡、故障切换及并发证据（PG-080，△）。 |
| 28 | 33 | 2.4.1 表一-3／14 | F1/S12 | **缺口、现场**。采购和供应商指标数据标准已有底稿，待实际数据对账和正式审签（PG-100–103）。 |
| 29 | 34 | 2.4.1 表一-5／14 | F1/S12、F3 | **缺口、现场**。已有采购相关大屏资产；待甲方确认指定驾驶舱清单，修复批次问题并以真实角色、部门和数据验收（PG-105）。 |

### 原表之外的交付取证

- 协议第 12 页要求 1,000 在线、200 并发，单表查询 ≤3 秒、复杂查询 ≤6 秒，并规定持续负载指标。当前有压测脚本和计划，缺独立会话与混合负载、真实查询和分项阈值的正式结果（PG-081–083）。[性能压测方案](../../../../docs/delivery-v2.2.5/07-performance-benchmark-plan-and-scripts.md)
- 协议第 13–14 页列 12 类技术文件，交付台账另追踪其他条款的实施及部署材料。已有工程底稿和复用映射，仍缺本交付版正式报告、审签及规定纸质／电子交付和介质。第 17–18 页验收还要求内部测试与问题闭环记录。[交付与外部签收台账](../../../../docs/delivery-v2.2.5/08-acceptance-test-and-external-signoff-ledger.md)
- 现场仍需 PKI／USBKey 设备与真实认证联调、甲方确认后的主数据实际样例，以及采购和外部系统证据。若需调整协议范围，按协议第 15 页的合同变更规定办理（PG-142）。

## 本轮验证

| 阶段 | 当前结果 |
|---|---|
| 源码和本机测试 | 本地 Spring 配置加载及两项 Bean 初始化复现 P0。采集 Maven 定向 203/203 通过，其中 API 采集 61/61，采集任务 111/111，水位与留存 31/31。独立 MDM 单元 11/11 通过。admin 定向 15/16，1 项为门户菜单种子哈希契约失败。两个前端类型检查和 Chrome 95 legacy 构建均通过，定向 Vitest 19 个文件、152/152 通过。外部应用抽屉并行初跑超时，单线程复跑通过。 |
| 静态制品 | Shell 语法通过。仓库清单 376 个现有路径哈希匹配，`CONTENT-SHA256SUMS` 通过。独立缺件用例发现误放行，PJM r8 解包发现与新源码的差异。 |
| ARM64 正式构建与交付包 | 未执行。 |
| 容器部署 | 未执行。 |
| 真实页面与业务验收 | 未执行。包括真实 Chrome 95 运行、角色隔离、真实采购和外部系统、安全测评及客户签收。 |

采集定向命令为 `mvn -o -B -f source/dts-ingestion/pom.xml test -Dtest=ApiHttpEngineTest,IngestionTaskServiceTest,IncrementalSyncServiceTest,IncrementalWatermarkTest,IngestionRunArtifactRetentionServiceTest`。初跑有 49 条因沙箱拒绝本地 Socket 报错，允许本机模拟服务监听后全组复跑通过。MDM 使用 `mvn -o -B -f source/dts-mdm/pom.xml test`。前端在两个应用运行 `tsc --noEmit --incremental false` 和 `LEGACY_BROWSER_BUILD=1 vite build`，构建输出在临时目录。

GitNexus 1.6.12 已对同一 SHA 建立临时索引（17,550 文件、220,636 符号、985 条可见执行流）。用当前图核对增量谓词、备份、迁移和主数据消费的调用方。执行流存在预算裁剪，对于未解析调用用源码和差异复核。本轮是风险导向的代码复核与定向复跑。原 Feature 测试记录保留，未复跑的全量测试和协议验收场景仍以各自证据为准。

## Sprint 113 剩余交付顺序

1. 修复两类启动阻断，复跑平台和管理端真实 Spring 上下文及门户种子契约。
2. 在现有 F1、F2、F5、F6 任务下收口数据隔离、审批、脱敏、备份、模型发布、预演和主数据状态拉取。按失败与重试后的实际业务状态复验。
3. F3、F4 和 F1/S12 完成权威部门目录、采集水位和采购对账，刷新 PJM 交付归档并修正清单判定，通过实际 BI 查询取证。
4. 以所审修复提交走正式鲲鹏构建、部署和真实验收，补齐 Excel 对应条款的现场证据与正式材料。
