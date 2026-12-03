# DTS 数据管理平台 v2.2.5 验收测试与外部履约/签收责任台账

- **版本基线**：`origin/v2.2.5 @ ab2ab9163`（在 `b226dfb35` 与 `5653d35e3` 全套 **16 份正式交付文档底稿** 基础上完成 **Batch R6-1 对抗审计 P0/P1 加固** + **Batch R6-2 文档与台账校准**，见 [README.md](README.md)）
- **刷新日期**：2026-12-03
- **对应跟踪事项**：`PG-064～065, 067, 070～072, 084～088, 106, 113～119, 132～135, 141～144`（承接 `V225-F1/S12/T04` 全部外部材料、资质、介质、驻场、培训、质保与书面范围变更确认项；全量口径统一为：技术协议 [docs/req/dts.pdf](../req/dts.pdf) 原文对照 **125 条**、2026-12-02 复核版真实基线 GAP **45 条（`GAP-01`～`GAP-45`）**、逐项跟踪 PG/Jira **144 项（`PG-001`～`PG-144`）**）
- **编制原则**：严格区分**本仓库已交付且经本机验证的阶段 1 工程代码/离线治理包/脚本/16 份文档底稿（`STAGE1_ENGINEERING_READY`）**与**必须由鲲鹏实机、第三方测评机构或甲乙双方签署生成的阶段 2–4 外部证据（`PENDING_KUNPENG_BUILD` / `PENDING_EXTERNAL_EVIDENCE` / `PENDING_CUSTOMER_SIGNOFF`）**。严禁以源码存在或工程底稿冒充 ARM64 正式出包、容器部署、客户签收、机构测评通过或资质原件核验。

---

## 1. 四阶段验收状态总览（对应 Sprint 113 Gate Registry）

| 验收阶段 | 范围说明 | 当前状态 | 必备关闭条件 |
|---|---|---|---|
| **阶段 1：源码、本机测试、离线治理包与 16 份交付文档底稿（G2）** | `01d6180f1` → `b226dfb35` 全部 9 轮功能与离线包提交 + `5653d35e3`（Batch R5-2 16 份正式交付文档）+ **`ab2ab9163`（Batch R6-1 对抗审计 P0/P1 加固，86 文件）** + **Batch R6-2（文档与台账一致性校准）**，以及 7 套离线 dbt 模型交付包（含 `pjm` r8 重打包 + `procurement` r1 + 16 条采购域质量规则 + 3 套采购域驾驶舱大屏，`bin/verify-delivery-manifest.sh` `checked=383 missing=0 mismatches=0`） | **100% DONE（PASS / `STAGE1_ENGINEERING_READY`）** | 已完成本机编译、单元/PG 17.6 集成/契约与对抗回归测试、Chrome 95 legacy 构建、文档 0 断链/CSV 校验与交付清单 SHA-256 校验（`checked=383 missing=0 mismatches=0`） |
| **阶段 2：鲲鹏 ARM64 正式构建与出包（G3）** | 旧鲲鹏 `116.204.25.38`（同步目录 `/opt/s10-stack/v2.2.5`，分支 `v2.2.5`）干净工作区严格按 `imgversion.conf` 构建全量 ARM64 镜像、核验离线 dbt 包并导出两套正式软件安装介质与校验和 | **NOT_RUN / PENDING**（注：仅旧提交 `f5e0ddae3` 曾产过 `dts-patch-20261202-v225-r2`；`4f6238c41`～`ab2ab9163` 及 R6-2 尚未重建；`116.204.25.38` SSH 临时不可达暂挂） | 主机恢复后同步 `origin/v2.2.5`，核对分支、源码 SHA、镜像 ID/Digest、交付清单及两套光盘介质校验和（`PG-106`） |
| **阶段 3：纯部署目录容器部署与基线加固（G4 前置）** | 经用户确认后在 `116.204.25.38:/data/dts-stack` 及现场测试/正式双环境仅通过正式交付包执行升级部署、`bin/dts-keycloak-apply-security-policy.sh` 存量 `S10` realm 加固、F5 部门编码演练与 `upgrade.sh check` | **NOT_RUN / PENDING（须经用户确认）** | 完成升级健康检查、存量库 Liquibase 迁移校验（`20261202_01`～`20261202_19`）与双环境镜像 Digest 对账（`PG-067/070/132/135`） |
| **阶段 4：真实页面验收、实机压测、外部联调、第三方测评与客户终验签收（G4）** | Chrome 95 / 360（78+）/ 奇安信实机走查、`benchmark-dts-api.sh` 实机 500 QPS 压测（`PG-081～085`）、外部系统真机联调（`PG-066, 107～112, 136`）、信创运行库与四库实测（`PG-073/074`）、多节点 HA/LB 口径与实测（`PG-079/080` △）、采购/项目等业务域真实源对账（`PG-100～105, 140`）、指定机构离线/在线安全测评（`PG-064/065`）、16 份正式文档纸质 1 套 + 光盘 2 套定稿评审、现场培训与客户终验签收（`PG-116～119, 142`） | **NOT_RUN / PENDING** | 取得全部原始压测日志、第三方测评报告、实机联调对账单、`PG-142` 书面确认单及甲方盖章/签字扫描件并登记原件编号 |

---

## 2. 离线 dbt 模型包与治理资产核验汇总（阶段 1 已通过 `verify-delivery-manifest.sh`）

- **校验命令**：`bash bin/verify-delivery-manifest.sh`
- **校验结果**：**`[verify-delivery-manifest] checked=383 missing=0 mismatches=0`**（基线 `b226dfb35`）
- **7 套离线 dbt 模型交付包 + 采购域配套治理资产**：
  1. `pjm`：`pjm-dbt-model-20261113-r8-integrated.zip`（73 模型 / 168 测试，已在 `4cfd63680` 基于 `8924551d0` 按源码重打包并通过 `PjmR8DeliveryPackageContractTest`）
  2. `eqp`：`eqp-dbt-model-20261113-r3-integrated.zip`（24 模型 / 60 测试，`linux/arm64`）
  3. `finance`：`finance-dbt-model-20261113-r4-integrated.zip`（29 模型 / 87 测试，`linux/arm64`）
  4. `patent`：`patent-dbt-model-20261113-r5-integrated.zip`（7 模型 / 18 测试，`linux/arm64`）
  5. `research-contract`：`research-contract-dbt-model-20261113-r3-integrated.zip`（4 模型 / 14 测试，`linux/arm64`）
  6. `quality`：`quality-dbt-model-20261130-r5-integrated.zip`（17 模型 / 64 测试，`linux/arm64`）
  7. `procurement`：`procurement-dbt-model-20261202-r1-integrated.zip`（12 模型 / 3 外部 ODS 源 / 46 测试，二次全量构建业务数据零漂移，源码 `c6fcc9eab`，由 `d413da9a8` 入库并通过 `ProcurementDeliveryPackageContractTest`），配套 **`procurement-quality-rules.json`（16 条采购域质量规则，由 `b226dfb35` 入库并通过 `ProcurementGovernanceAssetsContractTest`）** 与 **3 套采购域驾驶舱大屏**（`screen-proc-plan-execution.json`、`screen-proc-supplier-performance.json`、`screen-proc-contract-progress.json`）。
- **诚实边界**：上述 7 套包与采购域资产的运行态部署（`runtimeDeployment`）及甲方真实源对账/页面验收（`actualCustomerUiAcceptance`）均严格保持 **`NOT_EXECUTED / PENDING`**。

---

## 3. 内部测试报告与 BUG 回归追踪归档规范（`PG-084 / PG-085 / PG-086`）

正式发布前由 QA 与研发基于独立成册的 [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md) 与 [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md)（承接 `worklog/v2.2.4/s10/release/20261201/md/02-测试报告.md`）汇总各阶段真实测试证据：

| 测试与追踪模块 | 对应 PG | 必附原始证据 | 当前状态 |
|---|---|---|---|
| 后端单测、PG 17.6 集成测试与契约测试（`01d6180f1` → `b226dfb35`） | `PG-084` | `mvn test` Surefire 汇总日志（含 `PjmR8DeliveryPackageContractTest`、`ProcurementDeliveryPackageContractTest`、`ProcurementGovernanceAssetsContractTest`、`SubjectDomainHierarchyTest`、`UnstructuredAssetServiceTest`、`ConnectorRegistryServiceTest`、`ApiBusinessKeyUpsertTest`、`KafkaIngestionServiceUnitTest`、`QueryPermissionServiceTest` 等） | **阶段 1 PASS（`b226dfb35`）**；待绑定最终 ARM64 正式包 SHA 归档 |
| 前端 TypeScript、Vitest、源码契约与 Chrome 95 legacy 构建 | `PG-084 / PG-072` | `tsc --noEmit`、`vitest run`（含 `HelpCenter.test.tsx`、`helpTopics.test.ts`、`MetadataStandardImportModal.test.tsx`、`SuggestedIngestionActionButton.test.tsx`、`SubjectDomainHierarchy.test.tsx` 等）、`LEGACY_BROWSER_BUILD=1 pnpm build` 原始日志 | **阶段 1 PASS（`b226dfb35`）**；待绑定最终正式包归档 |
| 脚本与多节点 HA 配置静态校验 | `PG-079/080/083/089` | `bash -n`（`benchmark-dts-api.sh`、`bin/dts-ha-check.sh`、`bin/dts-backup`、`bin/dts-keycloak-apply-security-policy.sh`）、`bin/dts-ha-check.sh --config-only`、`bin/verify-delivery-manifest.sh`（`checked=383 missing=0 mismatches=0`） | **阶段 1 PASS（`b226dfb35`）** |
| 鲲鹏 ARM64 整栈功能与 360（78+）/奇安信浏览器回归 | `PG-071 / PG-072 / PG-084` | 实机全模块功能截图与浏览器版本核验表 | **`PENDING_KUNPENG_RUN`** |
| 性能压测（在线 ≥1000 / 并发 ≥200 / 单表 ≤3s / 复杂 ≤6s / `mixed_core` ≥500 QPS 5 分钟）与异常故障测试 | `PG-081～083 / PG-085` | `benchmark-dts-api.sh` / JMeter 原始报告、异常注入记录与服务端资源曲线 | **`PENDING_KUNPENG_RUN`** |
| 重要 BUG、修复提交与回归结果追踪台账 | `PG-086 / PG-069` | Jira/Git 提交双向映射表（已收录至 [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md) 与 [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md)） | **阶段 1 工程修复与知识库底稿已合入；待阶段 2–4 正式包回归闭环** |

---

## 4. 外部资质、介质、运维、驻场与履约签收全量责任台账（全部为 PENDING）

| 协议编号 | Jira | 事项名称 | 协议条款 | 责任角色 | 必备真实外部证据（不可编造） | 当前状态 | 存档编号 / 签收人 |
|---|---|---|---|---|---|---|---|
| `PG-064` | `S10DC-310` | 指定机构离线安全测评及整改复测 | `2.3.2.10-1` | 安全 + PM | 离线测评报告、问题清单、整改说明及复测通过结论（绑定交付版本） | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-065` | `S10DC-311` | 指定机构在线安全测评及安全检测 | `2.3.2.10-1` | 安全 + PM | 在线测评与安全检测通过结论（绑定现场环境与版本） | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-067` | `S10DC-313` | 测试环境与正式环境双套核验 | `2.3.3.1-1` | 运维 + PM | 两套环境 IP/域名/用途清单、镜像 Digest 对账表及验收签字 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-070` | `S10DC-316` | 升级影响说明与先测试后正式发布证据 | `2.3.3.1-5` | 运维 + QA | 正式升级影响评估单、测试环境回归报告、发布批准单与正式包标识 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-071` | `S10DC-317` | 指定信创 CPU 和 OS 适配验证报告 | `2.3.3.2-1` | QA + 运维 | 甲方指定 CPU/OS 精确版本矩阵与安装/核心功能实测报告 | `PENDING_KUNPENG_RUN` | 待登记 |
| `PG-072` | `S10DC-318` | 指定 OS 及 360 极速（78+）/奇安信浏览器回归 | `2.3.3.2-2` | QA | 覆盖登录、核心治理、填报、大屏、导出的真机浏览器回归录屏/截图 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-087` | `S10DC-333` | 有效乙级及以上涉密信息系统集成资质核验 | `2.3.3.6-1` | 项目经理 | 有效期内（总体集成或软件开发类）资质核验结论编号（原件走受控渠道） | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-088` | `S10DC-334` | 有效武器装备科研生产保密资质核验 | `2.3.3.6-2` | 项目经理 | 有效保密资质核验结论编号（严禁向代码库上传涉密原件扫描图） | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-106` | `S10DC-352` | 交付含源码和补丁的两套正式软件安装介质 | `2.4.2-1` | 发布 + PM | 2 套光盘（含 ARM64 镜像、可执行程序、二开源码、补丁、SHA-256 清单）签收单 | `PENDING_RELEASE_MEDIA` | 待登记 |
| `PG-113` | `S10DC-359` | 驻场团队（≥3 人含项目经理）及经历核验 | `四-4-1/3` | 项目经理 | ≥3 名驻场名单、考勤/驻场记录、项目经理 ≥2 个同类项目证明 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-114` | `S10DC-360` | 至少 1 名数据治理专家项目服务核验 | `四-4-2` | 项目经理 | 专家委派函、身份核验记录及治理方案评审/咨询服务记录 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-115` | `S10DC-361` | 人员保密管理与人员变更审批核验 | `四-2/4` | 项目经理 | 参与人员保密协议/审查台账、人员变更提前申请与甲方批准单 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-116` | `S10DC-362` | 用户及三员培训实施与归档 | `四-5-1` | 实施 + PM | 甲方指定地点培训签到表、培训教材版本、实操考核及满意度记录 | `PENDING_CUSTOMER_TRAINING` | 待登记 |
| `PG-117` | `S10DC-363` | T0 确认及各阶段里程碑评审记录 | `五-1` | 项目经理 | T0 基准确认单及 T0+4/5/6/11/12/14 月各阶段评审纪要签字件 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-118` | `S10DC-364` | 全部交付物评审与客户最终验收签署 | `五-2-1/2/3` | 项目经理 | 16 份正式交付文档（含协议 2.4.1 全 12 类 + 专项文档，纸质 1 套+光盘 2 套）与软件产品总验收签字盖章件 | `PENDING_FINAL_SIGNOFF` | 待登记 |
| `PG-119` | `S10DC-365` | 一年质保及重大问题响应服务安排 | `七` | 运维 + PM | 质保承诺书、7×24 联系人、重大问题 2h 回复方案/4h 到场机制及服务记录表 | `PENDING_FINAL_SIGNOFF` | 待登记 |
| `PG-132` | `S10DC-378` | 一键运维部署脚本离线安装与回滚实操验收 | `2.3.3.1-2` | 运维 | 基于正式交付包的离线部署及 `bin/dts-upgrade-rollback` 实操记录与签字 | `PENDING_KUNPENG_RUN` | 待登记 |
| `PG-134` | `S10DC-380` | 自动化运维与故障演练实操取证 | `2.3.3.3-3` | 运维 | 定时备份、`bin/dts-backup --restore` 隔离恢复、告警触发处置与应急演练日志及签字 | `PENDING_KUNPENG_RUN` | 待登记 |
| `PG-135` | `S10DC-381` | 跨版本兼容升级扩展验收 | `2.3.3.3-5` | 运维 + QA | 旧版本平滑升级至 `v2.2.5` 的 Liquibase 迁移日志与业务数据一致性对账 | `PENDING_KUNPENG_RUN` | 待登记 |
| `PG-141` | `S10DC-387` | 项目需求调研与数据现状确认 | `2.3.1.3-1` | 实施 + PM | 调研纪要、数据现状盘点报告与甲方签字确认件 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-142` | `S10DC-388` | **项目范围变更的双方书面确认（关键风控）** | `四-1-1` | 项目经理 + 甲方 | 针对 `PG-073`（信创运行库）、`PG-075`（BI 标准口径）、`PG-079/080`（单节点 vs 多节点集群 △）、`PG-109`（QMIS 阶段口径）及 `GAP-30/31/32/34` 业务范围边界，统一签署书面变更确认单或补充协议 | `PENDING_CUSTOMER_SIGNOFF` | 待登记 |
| `PG-143` | `S10DC-389` | 项目执行与分包边界核验 | `四-3-1` | 项目经理 | 实际执行主体核验说明及甲方确认记录 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |
| `PG-144` | `S10DC-390` | 实施与交付安全环保技术交底 | `四-3-3` | 项目经理 | 现场安全/环保技术交底记录、控制措施与交底签到件 | `PENDING_EXTERNAL_EVIDENCE` | 待登记 |

---

## 5. `PG-142` 书面范围确认单标准模板

```markdown
### 项目技术边界与范围确认单（PG-142）
- 确认单编号：S10-DTS-CHG-2026-____
- 对应协议条款与 PG 编号：____________________________
- 原协议要求摘要：____________________________________
- 现场客观约束与协商确认方案：________________________
- 对进度、安全与验收标准的影响评估：__________________
- 承建方项目经理签字/日期：____________   甲方项目负责人签字/盖章/日期：____________
```
