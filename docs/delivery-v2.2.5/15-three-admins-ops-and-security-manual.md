# DTS 数据管理平台 v2.2.5 三员操作及系统维护手册

- **文档编号**：`DTS-V225-OPS-015`
- **对应协议条款**：`2.4.1-11`（三员操作及系统维护手册）、`2.3.2.10-1`（安全保密与三员分立要求）
- **对应跟踪编号**：`PG-096`、`PG-060`、`PG-061`、`PG-062`、`PG-041`～`PG-043` / `T091`
- **合规标准依据**：《涉及国家秘密的信息系统分级保护技术要求》（BMB17.1-2024 / BMB17.2-2024）
- **源码与脚本基线**：`v2.2.5 @ b226dfb35`
- **编制日期**：2026-12-02

---

## 1. 三员分立体系、权限互斥原则与角色映射

依据 BMB17.1-2024 / BMB17.2-2024 涉密信息系统分级保护要求，DTS 数据管理平台严格落实 **“三员分立、权责明晰、相互制约、最小授权、操作留痕”** 原则。系统管理员、安全保密管理员、安全审计员三类角色由不同自然人专职担任，**严禁一人兼任两类及以上管理员角色**，且任一管理员均不得独自完成涉及系统安全边界变更的全流程。

### 1.1 BMB17 三员角色与 DTS 真实账号/权限映射表

> **实现对齐说明**：DTS 后端通过 `TriadAccountRegistry.java`（`source/dts-admin/src/main/java/com/yuzhi/dts/admin/security/TriadAccountRegistry.java`）与 `AuthoritiesConstants.java` 统一定义受保护三员账号和规范权限标识符，并兼容协议及 BMB17 常用别名。

| BMB17 三员岗位 | 默认内置账号（可配置） | DTS 规范权限角色（Keycloak / Spring Security） | 协议/历史兼容别名 | 管理端 / 平台端登录入口 | 核心权责摘要 |
|---|---|---|---|---|---|
| **系统管理员** | `sysadmin`（`dts.security.triad-display.sys-admin`） | **`ROLE_SYS_ADMIN`** | `SYSADMIN`、`ROLE_ADMIN` | 管理端默认首页 `/admin/my-changes`；菜单覆盖 `/admin/users`、`/admin/orgs`、`/admin/roles`、`/admin/portal-menus`、`/admin/ops`、`/admin/data-lake`、`/admin/infra-settings`、`/admin/model-governance-policy`、`/admin/workflows`；平台端驱动管理 `/foundation/jdbc-drivers` | 负责账号/组织/角色与菜单日常维护（敏感变更提交审批）、Keycloak 策略巡检与锁定账号解锁、系统参数/数据源与驱动维护、定时备份与隔离恢复演练、集群与服务运行维护 |
| **安全保密管理员** | 管理端审批：`authadmin`（协议/BMB17 称 `secadmin`）；平台安全配置协同：`opadmin` | 管理端：**`ROLE_AUTH_ADMIN`**；数据治理平台安全配置协同：**`ROLE_OP_ADMIN`** | `AUTHADMIN`、`secadmin`、`IAM_ADMIN`、`OPADMIN` | 管理端默认首页 `/admin/approval`（可只读复核 `/admin/audit`）；平台端数据安全中心 `/security/data-security`、`/security/dataset-access-approval`、`/governance/asset-grants` | 负责审批系统管理员提交的用户/角色/权限变更；配置人员与数据集密级分类分级、数据集访问审批策略、跨 6 通道行列权限与脱敏策略、审批流治理、敏感字段采样扫描与批量脱敏任务复核 |
| **安全审计员** | `auditadmin`（`dts.security.triad-display.auditor-admin`） | **`ROLE_SECURITY_AUDITOR`** | `ROLE_AUDIT_ADMIN`、`ROLE_AUDITOR_ADMIN`、`AUDITADMIN` | 管理端默认首页 `/admin/audit` | **独立只读监督岗**：检索、核查、分析与导出全平台、管理端及开放接口六要素审计日志，监督系统管理员与安全保密管理员的日常及高危操作合规性，核查审计告警与越权事件 |

### 1.2 三员权限互斥与系统级防护机制
1. **默认隐藏与保护**：`dts.admin.userlist.exclude-roles=ROLE_SYS_ADMIN,ROLE_AUTH_ADMIN,ROLE_SECURITY_AUDITOR,ROLE_OP_ADMIN` 将内置三员与运维账号排除在普通业务用户列表之外；`TriadAccountRegistry.isProtectedUsername()` / `isProtectedAuthority()` 禁止在普通页面误删或篡改受保护三员账号。
2. **三员访问来源 IP 管控**：通过 `dts.security.ip-allowlist.triad-usernames=sysadmin,authadmin,auditadmin` 支持针对三员登录终端配置源 IP 白名单，限制仅由指定安全运维终端登录管理端。
3. **管理端前端路由硬隔离**：`source/dts-admin-webapp/src/layouts/dashboard/nav/nav-data/nav-data-frontend.tsx` 与 `home-path.ts` 按三员角色硬隔离菜单与默认落点：
   - **系统管理员** 严禁审批自身提交的授权申请、严禁修改数据密级策略、严禁查看或删改安全审计日志；
   - **安全保密管理员** 严禁绕过审批直接修改底层服务器配置或创建隐藏超级账号、严禁删改审计日志；
   - **安全审计员** 仅具备审计中心只读检索与导出权限，严禁创建/启停账号、修改权限策略、操作业务数据或删除篡改任何审计记录。

---

## 2. 系统管理员（`sysadmin` / `ROLE_SYS_ADMIN`）操作手册

### 2.1 用户、组织机构与角色菜单维护
1. **组织机构维护（`/admin/orgs`）**：
   - 上游一体化平台推送的组织架构自动同步至主数据表；如需手工维护本地临时部门，必须使用统一前缀 `DTS-`（与 `DTS_MDM_LOCAL_DEPT_PREFIX` 一致），严禁以中文名称替代 ASCII `dept_code`。
   - 全平台部门编码收敛升级前，须按 §5.3 执行 `bin/dts-dept-code-unify.sh` 盘点与迁移。
2. **用户与角色维护（`/admin/users`、`/admin/roles`）**：
   - 新增/停用用户、重置初始密码、调整角色绑定时，系统将变更生成审批单并流转至 `/admin/my-changes`；**所有涉及角色权限变更的操作必须经安全保密管理员（`authadmin`）在 `/admin/approval` 审批通过后方可生效**。
   - 人员离职或岗位调动时，当日停用账号并同步触发 Keycloak 禁用与会话失效，禁止留存僵尸账号。
3. **门户菜单与系统配置（`/admin/portal-menus`、`/admin/ops`、`/admin/infra-settings`、`/admin/workflows`）**：
   - 维护门户端功能菜单可见性与数据密级标签；维护数据湖连接、外部集成参数（密码由 `InfraSettingsCryptoService` 加密落库）、模型发布治理策略与审批流节点配置。

### 2.2 Keycloak 安全策略核查与防爆破锁定账号解锁
1. **策略巡检（管理端 `/admin/ops` 安全策略卡片）**：
   - 查看 Keycloak `S10` Realm 实时回读状态，确认 **`readbackVerified=true`** 且无不合规告警（`GAP-23` 已取消空回读本地兜底，若出现回读失败必须立即排查 Keycloak 连通性与管理凭据，严禁忽略）。
   - 基线阈值：`passwordPolicy` 必须满足 `length(>=10)`、`upperCase(>=1)`、`lowerCase(>=1)`、`digits(>=1)`、`specialChars(>=1)`、`passwordHistory(>=5)`、`notUsername`；防爆破参数满足 `bruteForceProtected=true`、`failureFactor=5`、`waitIncrementSeconds=900`、`maxFailureWaitSeconds=1800`。
2. **防爆破锁定账号人工解锁（`/admin/users`）**：
   - 当合法用户因连续输错口令 ≥5 次被临时锁定（默认 15 分钟起、阶梯递增至 30 分钟）时，系统管理员核实本人身份与工单后，在用户列表点击对应账号的 **「解除登录锁定」** 调用 Keycloak Brute Force 解锁接口，同时向用户提示修改合规强口令。
   - 若发现同一账号或源 IP 在短时间内高频触发锁定，应立即通知安全审计员核查是否存在暴力破解攻击，**未排除攻击前不得盲目解锁**。

### 2.3 数据源与 JDBC 驱动管理
1. 商用或非开源数据库驱动（如达梦 `DmJdbcDriver18.jar`、人大金仓、Oracle `ojdbc`、SQL Server）不随源码镜像默认打包，统一放置于部署目录 `services/jdbc/`（挂载至容器 `/opt/dts/jdbc`）或通过平台端 **`/foundation/jdbc-drivers`** 受控上传登记。
2. 驱动变更后核对 `ConnectorRegistryService` 识别状态与测试连接结果，严禁在容器内部使用 `docker cp` 临时塞入驱动 JAR。

### 2.4 定时备份计划配置与 `--restore` 隔离恢复演练
1. 平台端 `/security/data-security` 第 5 页签「备份与恢复」用于配置定时全量/增量备份策略、查看 `SecurityBackupScheduler` 调度执行日志及校验和状态；失败任务自动触发 `OpsAlertRuleService` 高优先级告警。
2. 宿主机命令行标准备份与隔离恢复操作严格遵循 §5.2 Runbook，**严禁在未执行 `--restore-check` 或未指定隔离 `--target-dir` 的情况下覆盖 `/data/dts-stack`**。

---

## 3. 安全保密管理员（`secadmin` / `authadmin` + `ROLE_OP_ADMIN`）操作手册

### 3.1 账号与权限变更审批（管理端 `/admin/approval`）
1. 每日登录管理端 `/admin/approval` 处理系统管理员提交的用户新增、角色赋权、菜单调整、部门范围变更申请。
2. **审批核对四要素**：申请人岗位职责是否匹配、所申请角色是否违反三员互斥或最小权限原则、人员密级是否与所授数据范围匹配、申请理由与工单编号是否完整；不符合要求一律驳回并写明原因。

### 3.2 密级分级分类授权与数据集审批策略（平台端 `/security/data-security`、`/security/dataset-access-approval`）
1. **密级分级映射**：依据 `SecurityLevelCatalog` 与 `DataLevel`（`DATA_PUBLIC` / `DATA_INTERNAL` / `DATA_SECRET` / `DATA_CONFIDENTIAL`，对应公开/内部/秘密/机密分级口径），为数据集、非结构化文件资产（`GAP-34B`）与外部应用标注准确密级；**高密级资源严格遵循“上密下不可见、下密上可控”清关原则**。
2. **严格审批模式核查**：`v2.2.5` 默认开启 `GovernanceProperties` 严格模式，覆盖：
   - 标准制度附件上传/替换/删除审批（待审附件隐藏隔离，`uk_std_att_pending_replace` 防双活竞态）；
   - 元数据采集暂存区发布审批（`MetadataStagingApprovalService`）；
   - 数据集创建（需有效审批令牌或自动落入 `PENDING_APPROVAL` 暂存）、访问授权、归档（自动撤权并停用关联任务）、临时销毁与永久销毁全生命周期审批（`GAP-14`）；
   - 开放数据服务外部应用授权与受控写入开关（`allow_write` 默认 `false`，须双白名单审批开启，`GAP-19`）。

### 3.3 跨通道行列权限与脱敏策略配置（`GAP-38`）
1. 在 `/security/data-security` 配置数据集行级过滤规则（如 `resp_dept_code` 部门范围过滤、业务条件谓词）与列级脱敏规则（支持 `HASH`、`PARTIAL`、`PHONE_MASK`、`ID_CARD_MASK`、`EMAIL_MASK`、`NULLIFY`、`REDACT` 等策略）。
2. **统一策略生效验证**：配置保存后由单一无状态引擎 `DatasetRowColumnPolicyEvaluator`（State-Pull）跨 **SQL IDE、BI 探索分析、领导驾驶舱大屏、开放 API、数据预览、文件导出** 6 类通道一致执行；同时由 `dts-analytics`（`PlatformPermissionClient` → `QueryExecutionFacade` / `ScreenComplianceService` / `AnalysisPolicyPlanner`）实时消费 `maskingStrategies`。
3. 策略变更完成后，须使用普通低权限测试账号分别抽查 SQL 预览、BI 卡片、大屏与开放 API 返回报文，确认行数据与敏感列均已按预期拦截和脱敏。

### 3.4 敏感字段采样扫描与批量脱敏任务复核（`GAP-15`）
1. **敏感字段扫描（`SensitiveFieldDetectionPanel`）**：选择目标数据源与采样策略发起真实库采样扫描；扫描命中样例在界面与落库记录中**自动脱敏展示，不暴露原始明文**；安全保密管理员逐项复核命中结果并一键纳管生成列级脱敏策略。
2. **批量脱敏任务（`BatchMaskingJobsPanel`）**：复核源数据集、脱敏算法、目标写入表与目标写授权绑定一致性；执行后核对实际脱敏写入行数、任务状态与抽样预览，确认目标表无敏感明文泄露。

---

## 4. 安全审计员（`auditadmin` / `ROLE_SECURITY_AUDITOR`）操作手册

### 4.1 全链路六要素审计日志检索（`/admin/audit`）
`v2.2.5` 通过 `20261202_01_audit_entry_protocol_elements.xml`、`AuditEntry.java`、`AuditV2Service.java`、`AdminAuditRequestFilter.java`、`AuditLoggingFilter.java` 与 `OpenApiAccessFilter.java` 全面落盘协议六要素与 HTTP 诊断字段：

| 审计要素 | 数据库字段 | 记录范围与核查重点 |
|---|---|---|
| **操作时间** | `occurred_at` | 精确至毫秒的 UTC/东八区时间戳，用于事件时序还原与并发突刺排查 |
| **源 IP** | `source_ip` | 客户端真实访问来源 IP（经受信任代理头解析），核查是否来自非白名单网段 |
| **目标 IP** | `target_ip` | 被访问节点/服务 IP，区分管理端、门户端、开放接口网关 |
| **操作类型与操作人** | `action`、`actor`、`actor_roles` | 登录/登出、账号变更、审批通过/驳回、查询、导出、写入、归档、销毁、后台调度任务 |
| **受影响功能** | `affected_feature`、`module`、`resource_id` | 精确标识业务功能模块与被操作对象（数据集、标准附件、大屏、非结构化文件、开放 API） |
| **异常原因与状态** | `error_message`、`http_status`、`duration_ms` | **全覆盖 `401`（未认证）、`403`（越权/密级不足）、`404`（探测扫描）、`405`（非法方法）、`503`（下游降级不可用）、`500`（服务端异常）**，防旁路漏记 |

### 4.2 三员互审与高危告警复核流程
1. **监督系统管理员（`sysadmin`）**：每日按操作人筛选 `sysadmin`，核对新增/重置账号、菜单调整、集成参数修改、工作流修改是否均有对应工单编号；核查是否存在非运维窗口期的配置改动。
2. **监督安全保密管理员（`authadmin` / `opadmin`）**：每日核对高密级资产授权、行过滤/脱敏规则放宽、外部应用 `allow_write=true` 写权限开启、永久销毁审批记录，确保审批链完整、理由充分、无自我审批行为。
3. **异常状态码专项排查**：每日筛选 `http_status IN (401, 403, 404, 405, 503, 500)`：
   - 高频 `401`/`403` → 排查口令爆破、过期令牌滥用或低密级账号越权探测；
   - 高频 `404`/`405` → 排查自动化路径扫描或接口试探；
   - 连续 `503`/`500` → 联动系统管理员核查容器健康、数据库锁表或上游依赖异常。

### 4.3 合规审计报告导出与留存
1. 在 `/admin/audit` 按时间范围、操作人、模块、结果（成功/失败）及状态码组合筛选后，点击 **「导出审计记录」** 生成审计清单（导出操作自身同步写入审计日志）。
2. 按保密管理制度定期归档月度/季度三员审计检查报告，核验审计记录连续性（无断档、无非授权清空），审计数据库账户仅允许业务追加与审计员只读查询，**严禁授予审计表 `DELETE` / `TRUNCATE` 权限给日常运维账号**。

---

## 5. 核心运维与安全加固标准 Runbook

> 所有脚本均兼容 Docker 18.09（零 `docker exec -e`）并禁止在命令行参数中传入明文密码/令牌（一律通过 `.env`、环境变量或 `--password-stdin` / `--token-stdin` 传递）。

### 5.1 Runbook 1：Keycloak 存量 Realm 安全策略核查与幂等加固（`GAP-23`）
```bash
# Step 1（只读巡检，零修改）：核查现网 S10 Realm 是否完全符合 D-06 口令与防爆破基线
./bin/dts-keycloak-apply-security-policy.sh --dry-run --env-file /data/dts-stack/.env

# Step 2（经审批后幂等下发并自动执行 fail-closed 回读复核）：
./bin/dts-keycloak-apply-security-policy.sh --apply --env-file /data/dts-stack/.env
```
- **预期结果**：脚本退出码为 `0`；输出各项策略 `COMPLIANT`，且回读复查全部通过；修改口令复杂度仅影响后续新设/修改口令，**不强制踢出当前已登录会话**。
- **异常处理**：若返回非 `0` 且提示 `readback` 失败或参数漂移，立即检查 `dts-keycloak` 容器健康与 `.env` 中 `KC_ADMIN`/`KC_ADMIN_PWD`，严禁跳过检查继续发布。

### 5.2 Runbook 2：PG 17 全量/增量备份与 `--restore` 隔离恢复演练（`GAP-16`）
```bash
# 1. 执行全量备份（含 pg_dump -Fc、PG 17 物理 basebackup、app-config.tar.gz、app-data.tar.gz、SHA256SUMS）
./bin/dts-backup --mode full --dir /data/dts-backups/postgres --retention-days 14

# 2. 执行增量备份（基于最近一次有效物理备份 manifest；若 summarize_wal!=on 或无合法父基线自动安全回退全量）
./bin/dts-backup --mode incremental --dir /data/dts-backups/postgres --retention-days 14

# 3. 列出所有备份点与父子增量链
./bin/dts-backup --list --dir /data/dts-backups/postgres

# 4. 轻量级自动恢复校验（自动建临时 <db>_restore_check 库及临时目录执行 pg_verifybackup/pg_combinebackup，完毕自动清理）
./bin/dts-backup --restore-check latest --dir /data/dts-backups/postgres

# 5. 完整隔离目录恢复演练 — 第一步：默认 dry-run 演练计划（绝不修改 /data/dts-stack）
./bin/dts-backup --restore latest --target-dir /var/tmp/dts-restore-drill --dir /data/dts-backups/postgres

# 6. 完整隔离目录恢复演练 — 第二步：确认无误后在隔离目标目录落地还原（校验全链 SHA256SUMS + 解包 app-config/app-data + 重建 PG 数据）
./bin/dts-backup --restore latest --target-dir /var/tmp/dts-restore-drill --dir /data/dts-backups/postgres --confirm-apply
# 如需在独立测试主机校验 imgversion.conf 并拉起 Compose，可追加 --start-stack（严禁在生产宿主机同端口冲突拉起）
```
- **安全红线**：备份目录权限自动收紧为 `700`，备份文件 `600`；清理超期备份时自动保护仍被活跃增量链引用的父全量目录。

### 5.3 Runbook 3：全平台统一部门编码盘点、迁移与回退（`V225-F5`）
```bash
# 1. 只读盘点 dts-admin 组织与人员部门编码冲突（令牌通过 stdin 传入）
printf '%s\n' "${DTS_ADMIN_TOKEN}" | ./bin/dts-dept-code-unify.sh report --token-stdin --fail-on-conflicts

# 2. 跨 4 服务（dts-admin / dts-platform / dts-analytics / dts-ingestion）只读聚合盘点残留旧部门编码
printf '%s\n' "${DTS_ADMIN_TOKEN}" | ./bin/dts-dept-code-unify.sh audit-all --token-stdin --fail-on-conflicts

# 3. 停写窗口内先 dry-run 演练，再正式执行可回退按行迁移（自动回填缺失本地 DTS- 编码）
printf '%s\n' "${DTS_ADMIN_TOKEN}" | ./bin/dts-dept-code-unify.sh migrate --dry-run --token-stdin
printf '%s\n' "${DTS_ADMIN_TOKEN}" | ./bin/dts-dept-code-unify.sh migrate --batch unify-20261202-01 --token-stdin

# 4. 异常时按批次原子回退（仅恢复未被后续业务改写的行）
printf '%s\n' "${DTS_ADMIN_TOKEN}" | ./bin/dts-dept-code-unify.sh rollback --batch unify-20261202-01 --token-stdin

# 5. 复核零阻断冲突后，将 DEPT_CODE_UNIFIED 状态标记为 COMPLETE
printf '%s\n' "${DTS_ADMIN_TOKEN}" | ./bin/dts-dept-code-unify.sh complete --token-stdin
```

### 5.4 Runbook 4：无状态 HA 与 Traefik 负载均衡巡检（`GAP-26/27`）
```bash
# 离线/变更前静态合规检查（核对 4 个无状态服务副本数 >=2、`dts-platform` 保持单实例、无端口/容器名冲突、Traefik 健康检查标签完整）
./bin/dts-ha-check.sh --config-only

# 运行态在线巡检（核查容器副本健康状态与 Traefik /api/http/services 多上游注册情况）
./bin/dts-ha-check.sh --live --min-replicas 2
```

---

## 6. 安全事件与故障应急响应预案

| 应急场景 | 触发信号与初判 | 牵头与协同角色 | 标准处置步骤（封堵 → 止损 → 取证 → 恢复） |
|---|---|---|---|
| **S-01 疑似暴力破解或撞库攻击** | 审计中心 5 分钟内单源 IP 或单账号连续产生大量 `401` 或 Keycloak 锁定事件 | 安全审计员发现 → 安全保密员封禁 → 系统管理员排查 | ① 审计员立即导出源 IP 与受攻击账号清单留证；② 系统管理员核查防火墙/网关封禁异常源 IP，确认 `bruteForceProtected=true` 生效；③ 对疑似泄露密码的账号强制重置口令并吊销全部活跃会话；④ 形成安全事件通报归档。 |
| **S-02 越权访问或敏感数据疑似泄露** | 审计中心出现高频 `403`、异常大批量导出或用户反馈看到超密级/未脱敏字段 | 安全保密员牵头 + 安全审计员取证 + 系统管理员协同 | ① 立即暂停涉事外部应用令牌或禁用涉事用户账号；② 核查对应数据集密级、行过滤谓词及 `DatasetRowColumnPolicyEvaluator` 策略配置，修正遗漏脱敏规则；③ 审计员导出涉事时段全量查询/导出/下载六要素日志定损；④ 验证修复后恢复正常访问并提交整改报告。 |
| **S-03 数据集误入回收站或误归档** | 业务方报告资产不可见或下游任务报归档拦截 | 安全保密员审批 + 系统管理员核对 | ① **严禁直接操作底层数据库改状态**；② 在资产详情生命周期抽屉（`AssetLifecycleWorkbenchDrawer`）发起「恢复申请」（`RESTORE_REQUESTED`），经安全保密员审批后由 `CatalogLifecycleControlService` 自动按预存快照恢复原 `enabled` 与 `lifecycleStatus`（已保留原始恢复快照不被重复 `TRASH` 覆写）；③ 复核权限与调度恢复。 |
| **S-04 定时备份失败或增量链断裂** | `/ops/alerts` 触发备份告警或 `dts-backup --mode incremental` 告警回退 | 系统管理员处理 + 安全审计员复核 | ① 检查磁盘可用空间（`/data/dts-backups` 与 `/var/tmp`）及 PG 参数 `SHOW summarize_wal; SHOW wal_level;`；② 手动执行一次 `bin/dts-backup --mode full` 重建干净父全量基线；③ 紧接执行 `bin/dts-backup --restore-check latest` 验证可恢复性，消除告警。 |
| **S-05 核心服务异常重启或 Liquibase 锁卡死** | 容器反复 `Restarting`，日志报 `Waiting for changelog lock` | 系统管理员处理 | ① 先确认 `dts-pg` 健康且无另一实例正在执行迁移（`docker ps` 与 PG `pg_stat_activity`）；② 确认为历史强杀遗留死锁后，留存锁行快照记录，谨慎释放对应库 `databasechangeloglock` 锁并重启单服务；③ 核验全量表结构与健康检查恢复。 |

---

## 7. 三员例行巡检周期与登记表模板

### 7.1 例行巡检周期基线
- **每日巡检**：系统管理员检查容器运行态、磁盘水位（`< 80%`）、前一日备份与调度任务；安全保密员清空待审队列（`/admin/approval`、数据集访问与附件替换审批）；安全审计员核查高危失败登录、401/403/500 六要素日志及三员操作记录。
- **每周巡检**：系统管理员执行 1 次 `bin/dts-backup --restore-check latest` 与 `./bin/dts-keycloak-apply-security-policy.sh --dry-run`；安全保密员复核敏感字段扫描新发现命中项、到期临时授权与 `allow_write` 应用清单；安全审计员抽查 1 份完整业务审批闭环链条。
- **每月巡检**：三员联合开展权限盘点（清理离职/转岗多余权限）、审计日志完整性与归档核验、以及 1 次隔离目录 `--restore --target-dir`（至少 dry-run，季度执行 `--confirm-apply` 隔离演练）。

### 7.2 三员日常安全与运维检查登记表（归档模板）

| 检查日期 | 检查周期（日/周/月） | 系统管理员检查项与结果（服务/备份/策略巡检） | 安全保密员检查项与结果（审批/密级/脱敏扫描） | 安全审计员检查项与结果（六要素日志/三员互审/异常码） | 发现问题与整改单号 | 三员签字（系统 / 安全 / 审计） |
|---|---|---|---|---|---|---|
| ____-__-__ | 日检 / 周检 / 月检 | 正常 / 异常：________ | 正常 / 异常：________ | 正常 / 异常：________ | 无 / 编号：____ | ____ / ____ / ____ |
| ____-__-__ | 日检 / 周检 / 月检 | 正常 / 异常：________ | 正常 / 异常：________ | 正常 / 异常：________ | 无 / 编号：____ | ____ / ____ / ____ |
