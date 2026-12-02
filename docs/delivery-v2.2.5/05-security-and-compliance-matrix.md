# DTS 数据管理平台 v2.2.5 安全设计、BMB17 与等保/密评/商密控制项映射矩阵

- **对应协议事项**：`2.3.2.10-1` / `PG-061`（口令策略）、`PG-062`（登录失败保护）、`PG-063`（批准安全控制项与实现验证对应表）、`PG-064`（离线测评与整改复测材料）、`PG-065`（在线测评与安全检测材料）、`PG-066`（PKI/USBKey）、`PG-067`（测试与正式双环境核验）、`PG-070`（升级影响与先测试后发布）、`PG-071`（信创 CPU/OS 适配）、`PG-072`（360 极速 78+ / 奇安信浏览器兼容）
- **源码与配置基线**：分支 `v2.2.5`，Git HEAD `b226dfb35`（完整合入 `GAP-14`、`GAP-15`、`GAP-16`、`GAP-19`、`GAP-22`、`GAP-23`、`GAP-34B`、`GAP-38`、`GAP-40` 安全加固实现）
- **交付状态**：**阶段 1 代码级安全实现、单测/集成自检及 BMB17.1/17.2-2024 逐条源码映射矩阵已交付（`PG-063` 工程稿）；`PG-064` 离线安全测评与 `PG-065` 在线安全测评/密评正式报告与证书须由甲方指定第三方测评机构在目标现场实测出具（严禁自签或伪造，当前严格保持 `PENDING_EXTERNAL_EVIDENCE`）。**

---

## 1. 核心安全控制项到真实源码与配置的逐条映射矩阵（`PG-061～063`）

| 控制域 | 控制项与 GAP 编号 | 协议/合规参考 | 真实源码文件、迁移脚本与配置位置 | 阶段 1 工程验证状态 | 阶段 3–4 实机与外部测评说明 |
|---|---|---|---|---|---|
| **身份鉴别 — 口令复杂度与防爆破严格校验** | `GAP-23`：强口令正则校验、防爆破完整阈值核验与 fail-closed 回读防伪造 | `PG-061`、`PG-062` / BMB17 / 等保三级 | `services/dts-keycloak/realm-dts.json`（`length(10)`、大小写/数字/特殊字符、`passwordHistory(5)`、`notUsername`；`bruteForceProtected=true`、`failureFactor=5`、`waitIncrementSeconds=900`、`maxFailureWaitSeconds=1800`）；`KeycloakAdminRestClient.java`（`PASSWORD_POLICY_SPLITTER`/`PASSWORD_POLICY_TOKEN_PATTERN`/`NON_NEGATIVE_INT_PATTERN` 严格正则解析 + 取消空回读本地回退，未回读强制 `readbackVerified=false`）；`ops-config.tsx`；`bin/dts-keycloak-apply-security-policy.sh`（`--dry-run`/`--apply` + 零 `docker exec -e`） | **已实现并验证**（`KeycloakRealmSecurityPolicyTest` / `dts-admin` 536/536 PASS） | 现场按甲方批准阈值实测口令拒收、5 次失败锁定、阶梯等待、人工解锁与 `--apply` 回读取证 |
| **身份鉴别 — 双因子 PKI/USBKey** | 普密（RSA/PM）与商密（SM2）USBKey 硬件证书 PKCS#7 签名登录 | `PG-066` / 商密应用 | `PkiChallengeService.java`、`PkiVerificationService.java`、`PkiAuthProperties.java`、`docs/intergration/pki/pki-crypto-modes.md` | **代码链路已实现** | 依赖甲方真机 USBKey、CA 根证书及厂商验签网关/SDK JAR 实测 |
| **权限管理 — 三员分立与互斥保护** | 系统管理员、安全保密管理员、安全审计员权责互斥与独立操作界面 | `PG-096` / BMB17.1/17.2 | `TriadAccountRegistry.java`、`AuthoritiesConstants.java`（`ROLE_SYS_ADMIN`、`ROLE_AUTH_ADMIN`、`ROLE_SECURITY_AUDITOR` + 平台安全协同 `ROLE_OP_ADMIN`）、`application.yml`（`exclude-roles` 与 `triad-usernames` IP 白名单）、`dts-admin-webapp` `nav-data-frontend.tsx` / `home-path.ts` | **已实现并验证**（`dts-admin` 536/536 + `dts-admin-webapp` Vitest 88/88 PASS） | 现场核验三员互斥账号清单、管理端 IP 白名单与无自审闭环 |
| **访问控制 — 跨 6 通道统一行列权限与脱敏** | `GAP-38`：单一权威无状态评估器统一覆盖 6 通道 + `dts-analytics` 全链路消费 `maskingStrategies` | `PG-038` / `PG-046～049` | `DatasetRowColumnPolicyEvaluator.java`（State-Pull 统一计算行谓词、部门/密级守卫与 `maskingStrategies`，覆盖 SQL IDE、BI、大屏、OpenAPI、数据预览、文件导出 6 通道）；`dts-analytics` `PlatformPermissionClient.java`、`QueryExecutionFacade.java`、`ScreenComplianceService.java`、`AnalysisPolicyPlanner.java`；`ScreenPublishedQueryService.java`（服务端强制 `IN ({{deptCodes}})`） | **已实现并验证**（`DatasetRowColumnPolicyEvaluatorTest`、`PlatformSourceReadPolicyClientTest`、`AnalysisPolicyPlannerTest` PASS） | 现场使用高低密级及跨部门测试账号对 6 类通道逐项做越权与脱敏一致性复核 |
| **访问控制 — 开放接口受控写入与行级密级守卫** | `GAP-19`：双白名单默认关闭 + 行级 `data_level` 防越权写入/篡改 | `PG-053` / BMB17 强制访问控制 | `source/dts-dataservice/.../20261202_01_app_write_grant.sql`（`allow_write default false`）；`20261202_08_data_api_write_policy.xml`；`OpenApiAccessFilter.java`（Token + IP 白名单 + Grant + `maxLevel` + 限流）；`SvcApiQueryService.java`（单次 ≤200 行、可写列白名单、INSERT 拒绝写入高于 `caller.maxLevel()` 的行、UPDATE 在 `WHERE` 强制注入 `data_level` 与行过滤谓词） | **已实现并验证**（`dts-dataservice` 96/96 + `dts-platform` 写入守卫测试 PASS） | 现场以低密级外部应用尝试 INSERT 高密级数据或 UPDATE 高密级行验证 403/零修改拦截 |
| **访问控制 — 非结构化文件资产密级清关** | `GAP-34B`：文件白名单、完整性校验、部门可见性与 `DataLevel` 密级清关 | BMB17 涉密载体管控 | `20261202_19_unstructured_file_asset.xml`、`CatalogUnstructuredAsset.java`、`UnstructuredAssetService.java`（50 MB 上限、扩展名白名单、SHA-256、`resolveUserMaxDataLevel()` 强制清关校验与全操作审计）、`UnstructuredAssetResource.java`、`UnstructuredAssetPanel.tsx` | **已实现并验证**（`UnstructuredAssetServiceTest` PASS） | 现场测试低密级或跨部门用户下载高密级文档被 403 拦截并留存审计 |
| **访问控制 — 资产与治理全生命周期防绕过** | `GAP-14 / GAP-08 / GAP-37`：创建审批门禁、附件防双活、归档撤权、防重复销毁覆写快照 | `PG-003`、`PG-032`、`PG-033` | `GovernanceProperties.java`（默认严格模式）；`CatalogDatasetResource.java`（无审批令牌强制落入 `PENDING_APPROVAL`）；`DatasetDataAccessApprovalService.java`（收紧维护者旁路）；`CatalogLifecycleControlService.java`（归档自动撤权停任务、`catalog_lifecycle_trash_fact` 防重复 `TRASH` 覆写快照）；`20261202_12_standard_attachment_replace_unique.xml`（`uk_std_att_pending_replace` + 悲观锁） | **已实现并验证**（`CatalogLifecycleGap14And37Test`、`CatalogDatasetCreateApprovalGateTest`、`DataStandardAttachmentApprovalIsolationTest` PASS） | 现场完整演练建表送审、附件并发替换、归档撤权、回收站恢复与永久销毁 |
| **数据防泄漏 — 敏感值采样扫描与批量脱敏** | `GAP-15`：真实库采样识别（样例脱敏）、批量脱敏写授权与目标一致性校验 | `PG-039`、`PG-040` | `20261202_05_sensitive_scan_and_masking_job.xml`、`MaskingFunctions.java`、`CatalogMaskingService.java`、`SensitiveScanService.java`、`BatchMaskingJobService.java`、`SensitiveFieldDetectionPanel.tsx`、`BatchMaskingJobsPanel.tsx` | **已实现并验证**（`SensitiveScanServiceTest`、`BatchMaskingJobAuthorizationAndIntegrityTest` PASS） | 使用脱敏测试库验证采样识别不泄明文及批量脱敏结果行数与掩码正确性 |
| **备份恢复安全 — PG 17 增量、应用快照与隔离恢复** | `GAP-16`：PG 17 `summarize_wal`、`app-data.tar.gz`、`--restore-check` 与 `--restore --target-dir` 隔离演练 | `PG-041～043` | `20261202_06_security_backup_schedule.xml`、`SecurityBackupService.java`、`SecurityBackupScheduler.java`、`bin/dts-backup`（目录 `700` / 文件 `600`、全链 `SHA256SUMS`、默认 dry-run、严禁默认改写 `/data/dts-stack`）、`services/dts-pg/conf/pg17-incremental-backup.conf` | **已实现并验证**（`SecurityBackupRealExecutionTest` PASS） | 目标鲲鹏环境实测全量→增量→`--restore-check`→`--restore --target-dir` 留存原始日志 |
| **安全审计与内部运维鉴权 — 六要素防绕过** | `GAP-22 / GAP-40`：覆盖 401/403/404/405/503/500 六要素审计、`/management/metrics/**` 令牌只读与质量工单白名单 | `PG-060` / BMB17 审计完整性 | `20261202_01_audit_entry_protocol_elements.xml`、`AuditEntry.java`、`AuditV2Service.java`、`AdminAuditRequestFilter.java`、`AuditLoggingFilter.java`、`OpenApiAccessFilter.java`；`dts-admin` `SecurityConfiguration.java`（`/management/metrics/**` 仅内部服务令牌 `GET`）；`IssueTicketService.java`（工单自动派发与更新字段白名单） | **已实现并验证**（`AuditLoggingFilterTest`、`AdminMetricsSecurityTest`、`IssueTicketServiceAutomaticAuditTest` PASS） | 现场抽检成功、越权、异常码、后台任务六要素完整性与导出审计留痕 |
| **密钥、凭证与组件漏洞治理** | 敏感配置加密存储、SHA-256 令牌摘要、基础镜像基线锁定 | 等保 / 密评 / 漏扫 | `InfraSettingsCryptoService.java`、`DataStandardCrypto.java`、`YonbipOpmCredentialService.java`、`TokenCodec.java`、`imgversion.conf`（Traefik `3.5.2`、PG `17.6`、Keycloak `26.3.4`、Kafka `4.1.2`）；已归档 `CVE-2026-123007` 专项核查 | **已实现并核查** | 配合第三方测评机构开展离线漏洞扫描、渗透测试与密评密码模块核验 |

---

## 2. BMB17.1-2024 / BMB17.2-2024 分级保护控制项到源码逐条映射表

| BMB17 控制大类 | 核心合规控制要求 | DTS 源码与配置实现落点 | 工程落地状态 |
|---|---|---|---|
| **1. 身份鉴别与登录保护** | 唯一身份标识、强口令复杂度与历史口令限制、连续认证失败锁定与解锁、双因子硬件证书鉴别 | `realm-dts.json` + `KeycloakAdminRestClient.java`（`GAP-23` 严格正则与 fail-closed 回读）+ `bin/dts-keycloak-apply-security-policy.sh` + `PkiChallengeService.java` / `PkiVerificationService.java` | **代码与脚本就绪**（真机 USBKey 待现场联调） |
| **2. 三员分立与权限制约** | 系统管理员、安全保密管理员、安全审计员角色互斥、禁止自审、管理终端 IP 限制 | `TriadAccountRegistry.java`、`AuthoritiesConstants.java`、`application.yml`（`exclude-roles` / `triad-usernames`）、`dts-admin-webapp` `nav-data-frontend.tsx`（审批/审计/系统配置硬隔离） | **已实现并验证** |
| **3. 强制访问控制与密级标记** | 主体（用户/应用）与客体（数据集/行记录/非结构化文件）密级标记与清关判定，防止高密低流与低密篡改高密 | `SecurityLevelCatalog.java`、`DataLevel.java`、`DataLevelSqlHelper.java`、`DatasetRowColumnPolicyEvaluator.java`（`GAP-38`）、`SvcApiQueryService.java`（`GAP-19` 行级写守卫）、`UnstructuredAssetService.java`（`GAP-34B` 密级清关） | **已实现并验证** |
| **4. 数据全生命周期管控** | 涉密数据创建、存储、使用、共享、归档、销毁全流程审批与可追溯；临时文件防明文落盘 | `CatalogDatasetResource.java`、`CatalogLifecycleControlService.java`（`GAP-14`）、`DataStandardAttachmentService.java`（`GAP-08`）、`docker-compose-app.yml` `/apptmp` 内存 `tmpfs`（`mode=1700`） | **已实现并验证** |
| **5. 数据防泄漏与动态/批量脱敏** | 敏感字段识别、多通道一致脱敏输出、离线脱敏写授权控制 | `SensitiveScanService.java`、`BatchMaskingJobService.java`（`GAP-15`）、`DatasetRowColumnPolicyEvaluator.java` + `dts-analytics` `maskingStrategies`（`GAP-38`） | **已实现并验证** |
| **6. 安全审计与日志保护** | 完整记录操作时间、主体、源/目标 IP、操作类型、受影响功能与异常原因，覆盖越权与异常状态码，审计员独立只读 | `20261202_01_audit_entry_protocol_elements.xml`、`AuditEntry.java`、`AdminAuditRequestFilter.java`、`AuditLoggingFilter.java`、`OpenApiAccessFilter.java`（`GAP-22` 覆盖 401/403/404/405/503/500） | **已实现并验证** |
| **7. 数据备份与隔离恢复** | 定期全量/增量备份、备份文件权限收紧与校验和保护、定期开展不影响生产的隔离恢复验证 | `bin/dts-backup`（700/600 权限、`app-data.tar.gz`、`SHA256SUMS`、`--restore-check`、`--restore --target-dir`）、`SecurityBackupService.java`、`SecurityBackupScheduler.java`（`GAP-16`） | **已实现并验证** |
| **8. 密码应用与传输存储保护** | 管理凭据/数据源密码加密存储、令牌摘要存储、HTTPS/TLS 传输、禁止命令行明文传参 | `InfraSettingsCryptoService.java`、`TokenCodec.java`、Kafka TLS/SSL 接入、Traefik HTTPS 终端、全部运维脚本 `--password-stdin`/`--token-stdin` | **代码与脚本就绪**（国密硬件密码机替换按批准密评方案适配） |

---

## 3. 第三方安全测评与密评外部前置清单（`PG-064 / PG-065`）

> [!CAUTION]
> 以下所有外部测评、漏扫、渗透与密评结论均须由**甲方指定第三方权威测评机构**在目标现场基于最终冻结交付包实测出具，当前状态严格保持 **`PENDING_EXTERNAL_EVIDENCE`**，**严禁任何自签、套用历史版本报告或提前宣称通过**。

| 测评阶段 | 对应 PG | 当前状态 | 责任主体 | 平台方配合准备材料 | 外部待取得正式结论件 |
|---|---|---|---|---|---|
| **离线安全测评与整改复测** | `PG-064` | **`PENDING_EXTERNAL_EVIDENCE`** | 甲方指定测评机构 + 平台安全/研发 | 最终冻结版 `v2.2.5` ARM64 交付包、本映射矩阵、源码说明与依赖 SBOM | 指定机构盖章版《离线安全测评报告》、问题整改单及复测通过证明 |
| **在线安全测评与渗透检测** | `PG-065` | **`PENDING_EXTERNAL_EVIDENCE`** | 甲方指定测评机构 + 现场运维 | 甲方现场上线环境、三员测试账号、PKI 真机环境、六要素审计日志导出 | 指定机构盖章版《在线安全测评/安全检测通过报告》（绑定现场版本与环境） |
| **商用密码应用安全性评估（如适用）** | `PG-063` | **`PENDING_EXTERNAL_EVIDENCE`** | 密评机构 + 甲方安全主管 | PKI/SM2 验签说明（`pki-crypto-modes.md`）、HTTPS/TLS 网关配置与密评适用项清单 | 经甲方批准的《安全保密与密评方案》及密评通过结论（不适用项附书面依据） |

---

## 4. 双环境、信创 OS 与浏览器兼容核验清单（`PG-067 / PG-071 / PG-072`）

### 4.1 测试环境与正式环境双套核验（`PG-067`）
- **核验要素**：环境用途区分、服务器 IP/域名隔离、纯部署目录 `/data/dts-stack`、源码 Git SHA、`imgversion.conf` 镜像 Digest、数据库独立隔离及验收签字单（远程模拟验证机为 `116.204.25.38`，甲方现场测试/正式双环境清单待部署时登记于 [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md)）。

### 4.2 信创 CPU / 操作系统适配矩阵（`PG-071`）
- **已常态化验证基线**：华为鲲鹏 ARM64（`linux/arm64`）+ 银河麒麟 V10 / openEuler 22.03。
- **待甲方确认并实测（`PENDING_KUNPENG_RUN`）**：甲方采购合同指定的具体信创 CPU 型号与通过测评的 OS 精确小版本号（须在对应实机完成安装、核心业务流与导出回归并归档截图）。

### 4.3 终端操作系统与浏览器兼容回归矩阵（`PG-072`）
- **阶段 1 工程基线（已通过）**：`dts-platform-webapp` 与 `dts-admin-webapp` 严格遵守 Chrome 95 编码红线（禁用无 polyfill 的 `.at()`/`Object.hasOwn()` 与原生 CSS 嵌套/`:has()`/`@container`，内置 36 套离线 GeoJSON 地图，零外部 CDN 依赖），默认开启 `@vitejs/plugin-legacy`（`chrome95` 目标）+ PostCSS 降级构建且均已通过构建校验。
- **阶段 4 现场必测浏览器清单（`PENDING_EXTERNAL_EVIDENCE`）**：
  1. 360 极速浏览器（内核版本 ≥ 78，含 86/95 极速模式）— 覆盖登录、菜单、建模画布、填报导入、离线地图大屏交互、Word/Excel/PDF 导出；
  2. 奇安信可信浏览器（信创版/Windows 版）— 覆盖以上全场景及 USBKey 插件调用；
  3. 信创桌面 OS（统信 UOS / 银河麒麟桌面版）内置浏览器 + Windows 10/11 Edge/Chrome。
