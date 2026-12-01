# DTS 数据管理平台 v2.2.5 安全设计、等保/密评/商密控制项映射矩阵

- **对应协议事项**：`PG-061`（口令策略）、`PG-062`（登录失败保护）、`PG-063`（批准安全控制项与实现验证对应表）、`PG-064`（离线测评与整改复测材料）、`PG-065`（在线测评与安全检测材料）、`PG-066`（PKI/USBKey）、`PG-067`（测试与正式双环境核验）、`PG-070`（升级影响与先测试后发布）、`PG-071`（信创 CPU/OS 适配）、`PG-072`（360 极速 78+ / 奇安信浏览器兼容）
- **交付状态**：**代码级安全实现与逐条源码对照矩阵已交付（`PG-063` 工程稿）；离线/在线测评结论报告与密评证书须由甲方指定第三方测评机构在目标现场实测出具（`PG-064 / PG-065` 严禁自签或伪造）。**

---

## 1. 安全控制项到真实源码与配置的逐条映射矩阵（`PG-063`）

| 控制域 | 控制项要求 | 协议/合规参考 | 真实源码文件与配置位置 | 工程验证状态 | 外部测评前置/说明 |
|---|---|---|---|---|---|
| **身份鉴别 — 口令复杂度** | 强口令长度、字符集组合、历史口令防重用、禁止含用户名 | `PG-061` / 等保三级 / 分级保护 | `services/dts-keycloak/realm-dts.json:41`（`passwordPolicy`: `length(10) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and passwordHistory(5) and notUsername`）；`bin/lib/dts-keycloak-realm.sh`（幂等补齐存量 Realm） | **已实现（S0/T04）** | 按甲方最终批准安全方案阈值微调参数并截图留证 |
| **身份鉴别 — 登录失败保护** | 连续失败锁定、逐步延长锁定时间及安全保密员人工解锁 | `PG-062` / 等保三级 / 分级保护 | `services/dts-keycloak/realm-dts.json:42-50`（`bruteForceProtected=true`, `failureFactor=5`, `waitIncrementSeconds=900`, `maxFailureWaitSeconds=1800`）；`KeycloakAdminRestClient.java`、`KeycloakApiResource.java`、`ops-config.tsx` / `user-management.tsx` | **已实现（S0/T04）** | 现场按批准阈值实测锁定触发、倒计时恢复及人工解锁 |
| **身份鉴别 — 双因子 PKI/USBKey** | 支持普密（RSA/PM）与商密（SM2）USBKey 硬件证书 PKCS#7 签名登录 | `PG-066` / 商密应用 | `PkiChallengeService.java`、`PkiVerificationService.java`、`PkiAuthProperties.java`、`docs/intergration/pki/pki-crypto-modes.md` | **代码链路已实现** | 依赖甲方真机 USBKey、CA 根证书及厂商验签网关/SDK JAR 实测 |
| **权限管理 — 三员分立** | 系统管理员、安全保密员、安全审计员权责互斥与独立操作界面 | `PG-096` / 分级保护 | `source/dts-admin/` 角色与菜单种子（`portal-menu-seed.json`、`role-menu-defaults.json`）、`dts-admin-webapp` 独立前端 | **已实现** | 结合甲方安全方案核验最终三员账号清单与权限矩阵 |
| **访问控制 — 数据密级与行列级权限** | 按目录/表/行/列及 8 类操作执行细粒度控制，前端/API/OpenAPI/BI 一致拦截 | `PG-038` / `PG-046～049` | `SecurityLevelCatalog.java`、`AssetActionMatrixPanel.tsx`、`ScreenPublishedQueryService.java`（服务端强制 `deptCodes` 行级范围过滤）、`OpenApiAccessFilter.java`（Token + IP 白名单 + Grant + `maxLevel` + 限流） | **已实现** | 现场使用高低密级及不同部门测试账号逐项越权验证 |
| **访问控制 — 治理与生命周期防绕过** | 标准附件、元数据采集发布、生命周期六阶段（含归档/销毁）、模型发布质量门禁默认严格审批 | `PG-003, 032, 033` | `GovernanceProperties.java`（默认严格模式）、`ModelPublicationQualityReconciler.java`（默认启用质量门禁）、`DataStandardAttachmentService.java`、`MetadataStagingApprovalService.java`、`CatalogLifecycleControlService.java` | **已实现（S0/S1/S5）** | 现场在严格模式下完整演练送审/批准/驳回及临时/永久销毁 |
| **数据防泄漏 — 敏感值扫描与脱敏** | 支持动态脱敏函数、自定义敏感值抽样扫描（样例掩码留存）与批量脱敏任务 | `PG-039, 040` | `MaskingFunctions.java`、`CatalogMaskingService.java`、`SensitiveScanService.java`、`BatchMaskingJobService.java`、`SensitiveFieldDetectionPanel.tsx`、`BatchMaskingJobsPanel.tsx` | **已实现（S6/T01–T02）** | 使用脱敏样本验证正则/关键字命中与批量脱敏输出不漏原值 |
| **密钥与凭证保护** | 外部数据源密码、用友 OPM 凭证加密存储；备份脚本严禁明文口令日志 | 等保 / 密评 | `InfraSettingsCryptoService.java`、`DataStandardCrypto.java`、`YonbipOpmCredentialService.java`、`TokenCodec.java`（SHA-256 令牌摘要）、`bin/dts-backup`（目录 `700` / 文件 `600`） | **已实现** | 若密评要求硬件密码机/国密 SM4 替换存储加密，按批准密评方案适配 |
| **安全审计 — 协议六要素日志** | 记录时间、源 IP、目标 IP、操作、受影响功能、异常原因，覆盖成功/越权/异常/后台任务 | `PG-060` | `AuditEntry.java`、`20261202_01_audit_entry_protocol_elements.xml`、`AuditV2Service.java`、`AuditIngestResource.java`、`AdminAuditRequestFilter.java`、`audit-center.tsx` | **已实现（S10/T03）** | 现场抽样核查成功、401/403、业务异常与后台调度六要素完整性 |
| **备份恢复安全** | 定时全量 + PG 17 增量备份、SHA256 校验和与隔离恢复验证 | `PG-041～043` | `SecurityBackupScheduler.java`、`bin/dts-backup`、`services/dts-pg/conf/pg17-incremental-backup.conf`、`services/dts-pg/init/20-enable-incremental-backup.sh` | **已实现（S6/T03–T04）** | 在目标鲲鹏环境执行完整全量→增量→`--restore-check` 留存日志 |
| **组件漏洞治理** | Nginx/基础镜像已知高危 CVE 排查与版本基线锁定 | 离线/在线安全检测 | `imgversion.conf`（Traefik 3.5.2、PG 17.6、Keycloak 26.3.4、Kafka 4.1.2）；已归档 CVE-2026-123007 专项核查记录 | **基线已核查** | 配合甲方指定机构开展离线漏扫、渗透与源码审计复测 |

---

## 2. 第三方安全测评与密评外部前置清单（`PG-064 / PG-065`）

| 测评阶段 | 对应 PG | 责任主体 | 平台方配合准备材料 | 外部待取得正式结论件（**严禁伪造**） |
|---|---|---|---|---|
| 离线安全测评与整改复测 | `PG-064` | 甲方指定测评机构 + 平台安全/研发 | 最终冻结版 `v2.2.5` ARM64 交付包、本对照矩阵、源代码说明与依赖 SBOM | 指定机构盖章版《离线安全测评报告》、问题整改单及复测通过证明 |
| 在线安全测评与渗透检测 | `PG-065` | 甲方指定测评机构 + 现场运维 | 甲方现场上线环境、三员测试账号、PKI 真机环境、日志审计导出 | 指定机构盖章版《在线安全测评/安全检测通过报告》（绑定现场版本与环境） |
| 商用密码应用安全性评估（如适用） | `PG-063` | 密评机构 + 甲方安全主管 | PKI/SM2 验签说明（`pki-crypto-modes.md`）、HTTPS/TLS 网关配置与密评适用项清单 | 经甲方批准的《安全保密与密评方案》及密评通过结论（不适用项写明书面依据） |

---

## 3. 双环境、信创 OS 与浏览器兼容核验清单（`PG-067 / PG-071 / PG-072`）

### 3.1 测试环境与正式环境双套核验（`PG-067`）
- **核验要素**：环境用途区分、服务器 IP/域名隔离、部署目录 `/data/dts-stack`、源码 Git SHA、`imgversion.conf` 镜像 Digest、数据库独立隔离及验收签字单（当前模拟现场环境为 `116.204.25.38`，甲方现场测试/正式双环境清单待部署时登记于 `08-acceptance-test-and-external-signoff-ledger.md`）。

### 3.2 信创 CPU / 操作系统适配矩阵（`PG-071`）
- **已常态化验证基线**：华为鲲鹏 ARM64（`linux/arm64`）+ 银河麒麟 V10 / openEuler 22.03。
- **待甲方确认并实测**：甲方采购合同指定的具体信创 CPU 型号与通过测评的 OS 精确小版本号（须在对应实机完成安装、核心业务流与导出回归并归档截图）。

### 3.3 终端操作系统与浏览器兼容回归矩阵（`PG-072`）
- **工程基线**：`dts-platform-webapp` 与 `dts-admin-webapp` 严守 Chrome 95 编码红线（禁用无 polyfill JS API、禁用原生 CSS 嵌套与 `:has()`/`@container`、无外部 CDN 依赖），默认开启 legacy 构建产物。
- **现场必测浏览器清单**：
  1. 360 极速浏览器（内核版本 ≥ 78，含 86/95 极速模式）— 覆盖登录、菜单、建模画布、填报导入、大屏交互、Word/Excel/PDF 导出；
  2. 奇安信可信浏览器（信创版/Windows 版）— 覆盖以上全场景及 USBKey 插件调用；
  3. 信创桌面 OS（统信 UOS / 银河麒麟桌面版）内置浏览器 + Windows 10/11 Edge/Chrome。
