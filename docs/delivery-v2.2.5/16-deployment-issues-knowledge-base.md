# DTS 数据管理平台 v2.2.5 部署与运维问题库文档

- **文档编号**：`DTS-V225-KB-016`
- **对应协议条款**：`2.3.3.1-4`（部署问题与解决方案库）、`2.3.3.5-1`（重要问题闭环追踪）
- **对应跟踪编号**：`PG-069`、`PG-086` / `T060`
- **知识库基线**：汇总 `v2.2.4` → `v2.2.5 @ ab2ab9163`（含 Batch R5-1/R5-2 与 **Batch R6-1 对抗审计加固 / Batch R6-2 文档校准**）真实工程研发、鲲鹏 ARM64 构建、离线部署与回归测试中暴露并彻底解决的 **16 个典型问题**
- **编制与刷新日期**：2026-12-03（阶段 1 知识库底稿已就绪；阶段 2–4 远程鲲鹏 ARM64 构建、`/data/dts-stack` 部署与现场实机问题均保持 `NOT_RUN / PENDING`，待实机阶段持续追加）

---

## 1. 快速索引（按故障域分类）

| 故障域 | 问题编号 | 核心关键词 | 影响组件 / 脚本 |
|---|---|---|---|
| **容器引擎与鲲鹏底座** | `KB-001`、`KB-002`、`KB-003`、`KB-016` | Docker 18.09 `seccomp`/`nproc`/`exec -e`、`/tmp` 16G tmpfs 溢出、容器缺 `python3`、Airflow 商用 JDBC 驱动挂载 | `builds/dts-build.sh`、`docker-compose*.yml`、`builds/dts-platform/Dockerfile*`、`ConnectorRegistryService` |
| **数据库与升级迁移** | `KB-004`、`KB-015` | PG 17.6 Liquibase 校验和冲突、`portal_menu` 序列主键冲突、Oracle/SQL Server `LIMIT` 语法不兼容 | `dts-admin` `20261202_03/04`、`dts-analytics` `SqlDialectHelper` |
| **安全认证与运维监控** | `KB-005`、`KB-014` | Keycloak 26 局部 `PUT` 清空 `email` & 空回读假合规、`dts-admin` `/management/metrics/**` 鉴权与默认端口漂移 | `KeycloakAdminRestClient`、`dts-keycloak-apply-security-policy.sh`、`SecurityConfiguration`、`OpsSystemMonitorService` |
| **信创前端与离线渲染** | `KB-006`、`KB-007` | Chrome 95 / 360 极速白屏（`.at()`/`Object.hasOwn`/`:has()`）、离线内网 GeoJSON 地图外链白屏 | `vite.config.ts`、`dts-platform-webapp` / `dts-admin-webapp`、`geoJsonCache.ts` + 36 套本地地图 |
| **数据采集、建模与治理** | `KB-008`、`KB-009`、`KB-010`、`KB-011`、`KB-012`、`KB-013` | dbt 离线包契约缺失、无主键水位线 >1 万行卡死、`LIMIT 1000` 质量计数截断、附件并发替换双 ACTIVE、回收站恢复缺归档/覆写快照、跨库建模围栏指引 | `PackageContractInventory`、`RealtimeIngestionRunner`、`QualityDatasetStatementExecutor`、`DataStandardAttachmentService`、`CatalogLifecycleControlService`、`ModelExecutionTargetSourceFence` |

---

## 2. 典型部署与运维问题详解（16 项真实闭环案例）

---

### `KB-001`：Docker 18.09 ARM64 鲲鹏环境容器线程创建失败及 `docker exec -e` 不兼容
- **影响范围**：鲲鹏 ARM64 旧版 Docker 18.09 宿主机构建容器、应用容器与运维脚本（`v2.2.3`～`v2.2.5`）
- **典型现象（Symptom）**：
  1. Java 21 / Keycloak / Maven / Node 构建或运行容器在旧版 Docker 18.09 启动时报 `pthread_create failed: Operation not permitted (EPERM)` 或 `clone3` 系统调用被拦截导致 JVM 崩溃。
  2. 运维脚本调用 `docker exec -e VAR=VAL ...` 在部分旧版 Docker 18.09/受限包装环境中失败或将敏感口令暴露于宿主机进程参数列表（`ps aux`）。
- **根因分析（Root Cause）**：
  - 旧版 Docker 18.09 默认 `seccomp` 配置不包含较新 glibc/JDK 21 使用的 `clone3` 系统调用，直接返回 `EPERM` 而非 `ENOSYS`，导致线程无法优雅回退 `clone`；同时容器默认 `nproc` 偏低在高并发编译或 JVM 启动时耗尽线程数。
  - `docker exec -e` 在旧版引擎兼容与凭据安全审计中均存在风险。
- **永久修复方案（Permanent Fix）**：
  - 在 `docker-compose-app.yml`、`docker-compose.legacy.yml`、`docker-compose.mdm.yml` 及 `builds/dts-build.sh`、`builds/lib/dts-model-checker.sh` 中统一显式注入 `--security-opt seccomp=unconfined` 与 `--ulimit nproc=65535`（Compose 中配置 `security_opt: [seccomp=unconfined]`）。
  - 在 `bin/dts-keycloak-apply-security-policy.sh` 与 `bin/lib/dts-keycloak-realm.sh` 中彻底移除 `docker exec -e`，所有管理凭据与 JSON 载荷统一经 `stdin` 管道传入容器执行。
- **验证命令（Verification Command）**：
  ```bash
  grep -n "seccomp=unconfined" docker-compose-app.yml docker-compose.mdm.yml builds/dts-build.sh
  ! grep -n "docker exec.* -e " bin/dts-keycloak-apply-security-policy.sh bin/lib/dts-keycloak-realm.sh
  ```

---

### `KB-002`：构建与打包阶段 `/tmp` 16G `tmpfs` 内存盘写满导致 OOM / 打包中断
- **影响范围**：鲲鹏构建/部署宿主机（`/tmp` 挂载为 16 GB `tmpfs` 内存文件系统）
- **典型现象（Symptom）**：
  - 执行 ARM64 镜像导出（`docker save`）、离线交付包打包、前端构建或隔离 dbt 契约测试时，中途报错 `No space left on device` 或宿主机可用内存骤降触发 OOM Killer 强杀容器。
- **根因分析（Root Cause）**：
  - 银河麒麟/openEuler 宿主机默认将 `/tmp` 挂载为大小约 16 GB 的 `tmpfs`（直接占用物理 RAM）；大体积镜像 tar 包、临时解压目录与构建上下文写入 `/tmp` 会迅速占满内存盘并挤占应用内存。
- **永久修复方案（Permanent Fix）**：
  - 构建脚本 `builds/dts-build.sh` 及契约测试脚本（`builds/dts-dbt/tests/*.sh`）统一避免将大型临时产物写入内存型 `/tmp`，默认改用基于磁盘分区的 `/var/tmp`（通过 `${TMPDIR:-/var/tmp}` 或输出目录同盘临时目录并在退出时 `trap` 清理）。
  - 容器运行态仅将受控小体积上传明文临时文件（`/apptmp`，配置明确 `size` 上限与 `mode=1700`）放入容器局部 `tmpfs`，防止明文落盘且避免失控增长。
- **验证命令（Verification Command）**：
  ```bash
  df -hT /tmp /var/tmp
  grep -n "/var/tmp" builds/dts-dbt/tests/structure-project-contract-test.sh builds/dts-dbt/tests/empty-ref-alias-test.sh
  ```

---

### `KB-003`：`dts-platform` 容器缺失 `python3` 导致脚本工作台 Python 沙箱执行失败
- **影响范围**：`dts-platform` 容器镜像（`v2.2.5` 新增脚本工作台真实执行能力）
- **典型现象（Symptom）**：
  - 用户在门户端 `/explore/etl/scripts` 脚本工作台提交并运行 Python 清洗脚本时，后端报错 `Cannot run program "python3": error=2, No such file or directory`，任务直接失败。
- **根因分析（Root Cause）**：
  - 早期 `dts-platform` 运行时基础镜像（精简 JRE 镜像）仅安装 `tzdata`、`ca-certificates`、`curl`，未包含 `python3` 解释器，导致 `ScriptStudioSandboxRunner` 调用 `python3 -I -S <script>` 失败。
- **永久修复方案（Permanent Fix）**：
  - 在提交 `4cfd63680` 中更新 `builds/dts-platform/Dockerfile` 与 `builds/dts-platform/Dockerfile.prebuilt`，在运行时镜像阶段显式安装 `python3` 并打印 `python3 --version` 验证。
  - 在离线构建文件 `builds/dts-platform/Dockerfile.offline` 中增加自动检查：优先复用预装 `python3` 的离线基础镜像，或自动安装 `/opt/offline-debs/*.deb` 离线包，缺失时给出明确构建期告警。
- **验证命令（Verification Command）**：
  ```bash
  grep -n "python3" builds/dts-platform/Dockerfile builds/dts-platform/Dockerfile.prebuilt builds/dts-platform/Dockerfile.offline
  # 部署后容器内验证：
  # docker exec dts-platform python3 -I -S -c "import sys; print(sys.version)"
  ```

---

### `KB-004`：PostgreSQL 17.6 存量库升级执行 `dts-admin` Liquibase 报校验和冲突及 `portal_menu` 序列主键冲突
- **影响范围**：`dts-admin` 存量库从 `v2.2.4` 或早期 `v2.2.5` 升级至 `v2.2.5 @ b226dfb35`
- **典型现象（Symptom）**：
  1. 已执行过早期 `20261202-03-portal-menu-data-filling-upgrade` 的存量库升级重启 `dts-admin` 时，Liquibase 报 `Validation Failed: 1 change sets check sum ... was: 9:xxx but is now: 9:yyy`，服务启动中断。
  2. 存量库插入「数据填报」菜单或其 `portal_menu_visibility` 角色可见性行时，报 `duplicate key value violates unique constraint "portal_menu_pkey"` 或 `"portal_menu_visibility_pkey"`。
- **根因分析（Root Cause）**：
  - `20261202_03` 在后续规范化对齐了 `dataFilling` 菜单元数据和可见性序列逻辑，导致已跑过旧版脚本的存量库出现 Liquibase MD5 校验和不匹配。
  - 存量库历史人工或脚本插数曾绕过序列，导致 `portal_menu` / `portal_menu_seq` 与 `portal_menu_visibility_seq` 的当前序列值落后于表中 `MAX(id)`。
- **永久修复方案（Permanent Fix）**：
  - 在 `source/dts-admin/src/main/resources/config/liquibase/changelog/20261202_03_portal_menu_data_filling_upgrade.xml` 添加 `<validCheckSum>ANY</validCheckSum>` 兼容已执行过初版的存量环境，并在插数前执行 `setval(..., GREATEST(COALESCE((SELECT MAX(id) FROM ...), 1), 1), true)` 同步序列。
  - 新增幂等补偿迁移 `20261202_04_portal_menu_data_filling_compat.xml`（带 `pg_advisory_xact_lock` 事务顾问锁），无论存量库还是全新库均自动对齐 `dataFilling` 的路径（`resource/data-filling`）、排序（`sort_order=5`）、规范元数据并按完整四元组 `(menu_id, role_code, permission_code, data_level)` 去重镜像可见性。
- **验证命令（Verification Command）**：
  ```bash
  grep -n "validCheckSum\|portal_menu_visibility_seq" \
    source/dts-admin/src/main/resources/config/liquibase/changelog/20261202_03_portal_menu_data_filling_upgrade.xml \
    source/dts-admin/src/main/resources/config/liquibase/changelog/20261202_04_portal_menu_data_filling_compat.xml
  # 本机单测与 PG 17.6 IT 回归：
  # mvn -f source/dts-admin/pom.xml test -Dtest=PortalMenuDataFillingUpgradeContractTest
  ```

---

### `KB-005`：Keycloak 26 局部 `PUT` 清空用户 `email` 及安全策略更新空回读误判合规（`GAP-23`）
- **影响范围**：`dts-admin` `KeycloakAdminRestClient`、管理端 `/admin/ops` 安全策略卡片、`bin/dts-keycloak-apply-security-policy.sh`
- **典型现象（Symptom）**：
  1. 在 Keycloak 26（启用声明式 UserProfile）中通过管理端局部修改用户属性后，用户的 `email` 与 `emailVerified` 字段被意外清空。
  2. 旧版安全策略检查仅做字符串子串匹配（例如 `length(8)` 误判或漏检防爆破具体数值阈值），且在回读返回空响应时错误回退至本地提交报文，将实际未落盘的配置误报为“合规”。
- **根因分析（Root Cause）**：
  - Keycloak 26 的 `PUT /admin/realms/{realm}/users/{id}` 会将请求体中缺失的顶层根字段（如 `email`、`emailVerified`）视作清空操作。
  - 旧版策略评估缺少严格数字正则解析及 fail-closed 回读门禁。
- **永久修复方案（Permanent Fix）**：
  - `KeycloakAdminRestClient.java` 在更新用户前先回读当前 `UserRepresentation`，显式保留已有 `email` 与 `emailVerified` 字段不丢失。
  - 提交 `5f8ee964d` 重写 `KeycloakAdminRestClient` 策略校验：使用 `PASSWORD_POLICY_SPLITTER`、`PASSWORD_POLICY_TOKEN_PATTERN`、`NON_NEGATIVE_INT_PATTERN` 严格解析全部口令与防爆破数值参数；移除空回读本地回退，未通过真实回读一律标记 `readbackVerified=false`（fail-closed）；同步统一 `ops-config.tsx` 与 `bin/dts-keycloak-apply-security-policy.sh` 校验口径。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-admin/pom.xml test -Dtest=KeycloakRealmSecurityPolicyTest
  ./bin/dts-keycloak-apply-security-policy.sh --dry-run --help
  ```

---

### `KB-006`：Chrome 95 / 360 极速浏览器前端白屏或 JS/CSS 语法报错
- **影响范围**：`dts-platform-webapp`、`dts-admin-webapp`（`PG-072`）
- **典型现象（Symptom）**：
  - 在 360 极速浏览器（Chromium 78/86/95 内核）或奇安信可信浏览器中打开管理端/门户端出现白屏，控制台报 `TypeError: xxx.at is not a function`、`Object.hasOwn is not a function`，或因 CSS `:has()` / 原生嵌套 / `@layer` 不支持导致布局大面积错乱。
- **根因分析（Root Cause）**：
  - `Array.prototype.at()`、`Object.hasOwn()`、`structuredClone()`、`findLast()`、CSS `:has()`、`@container`、原生 CSS 嵌套等特性在 Chrome 95 中原生不支持或表现不一致；若构建未默认启用 legacy 转译与 PostCSS CSS 降级插件，旧内核将直接解析失败。
- **永久修复方案（Permanent Fix）**：
  - 在 `source/dts-platform-webapp/vite.config.ts` 与 `source/dts-admin-webapp/vite.config.ts` 中默认开启 `legacyEnabled`（`buildTarget = "chrome95"`），集成 `@vitejs/plugin-legacy` 与 `unwrapCssLayers()` + `legacyCssFallbacks()` PostCSS 插件。
  - 在编码规范与 CI/审查门禁中明确禁用无 polyfill 的 ES2022+ API 与原生 CSS 嵌套/`:has()`，并通过 `tsc` + `Biome` + `pnpm build` 每次发布前验证。
- **验证命令（Verification Command）**：
  ```bash
  pnpm --dir source/dts-admin-webapp build
  pnpm --dir source/dts-platform-webapp build
  ```

---

### `KB-007`：完全离线涉密内网环境 BI 地图组件请求外部 URL 超时白屏（`GAP-42`）
- **影响范围**：`dts-platform-webapp` 大屏设计器与 BI 驾驶舱地图组件
- **典型现象（Symptom）**：
  - 在物理隔离、无公网访问权限的涉密现场环境中，打开含中国/省级地图的大屏组件时，浏览器长时间等待外部阿里云/CDN GeoJSON 请求直至超时，地图区域完全空白。
- **根因分析（Root Cause）**：
  - 旧版地图渲染缓存层回退请求公网 GeoJSON URL，在断网内网环境下必然超时失败。
- **永久修复方案（Permanent Fix）**：
  - 提交 `0e0df46c8` 在 `source/dts-platform-webapp/public/assets/geojson/` 下内置打包 **36 套精简离线 GeoJSON 地图**（`china.json`、`world.json` 及 34 个省级行政区划编码地图，总大小约 3.27 MB）。
  - 修改 `source/dts-platform-webapp/src/analytics/pages/screens/renderers/shared/geoJsonCache.ts` 仅从同源静态路径加载本地地图，彻底消除任何外部 URL 依赖。
- **验证命令（Verification Command）**：
  ```bash
  ls -1 source/dts-platform-webapp/public/assets/geojson/*.json | wc -l
  # 预期输出：36
  pnpm --dir source/dts-platform-webapp test -- geoJsonCache.test.ts
  ```

---

### `KB-008`：离线 dbt 模型包缺少 `target/manifest.json` 或 `catalog.json` 触发 `MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH`
- **影响范围**：`dts-platform` 离线模型包导入（`PackageContractInventory`、`ModelPackageInspectionWarnings`）及交付包构建流程
- **典型现象（Symptom）**：
  - 上传手工打包的 dbt 项目 ZIP 到平台模型工作台时，预检阻断并报错 `MODEL_IMPORT_PACKAGE_CONTRACT_MISMATCH`，提示缺少 `target/manifest.json`、`target/catalog.json` 或清单文件与包内资产不一致。
- **根因分析（Root Cause）**：
  - 离线交付包未经隔离 `dts-dbt` 容器完整执行 `dbt compile`/`dbt build`/`dbt docs generate`，导致缺失静态血缘与字段目录契约文件，直接导入会引发字段元信息不全、血缘断裂或下游指标失配。
- **永久修复方案（Permanent Fix）**：
  - 保持导入端 `PackageContractInventory` 严格契约门禁不降级，杜绝残缺模型包污染生产建模空间。
  - 所有标准域离线交付包（如 PJM r8 243/243 `dbt build`、Procurement r1 `procurement-dbt-model-20261202-r1-integrated.zip` 58/58 `dbt build`）均通过隔离 `postgres:17.6` + `dts-dbt:1.10.0` 完整构建生成 `manifest.json`/`catalog.json`/构建证据，并纳入 `delivery-manifest.json` 与契约单测守卫。
- **验证命令（Verification Command）**：
  ```bash
  ./bin/verify-delivery-manifest.sh
  mvn -f source/dts-platform/pom.xml test -Dtest=PjmR8DeliveryPackageContractTest,ProcurementDeliveryPackageContractTest
  ```

---

### `KB-009`：无主键表水位线增量单水位超过 10,000 行卡死及同水位低主键漏采（`GAP-10/31`）
- **影响范围**：`dts-ingestion` `RealtimeIngestionRunner`（实时/微批 JDBC 增量采集）
- **典型现象（Symptom）**：
  1. 无主键源表按时间戳水位线增量同步时，若单个相同时间戳下存在超过 10,000 条记录（如批量导数写入同一秒），旧版按单页 `LIMIT 10000` 拉取后推进水位线或死循环停滞，导致数据卡死、丢数或重复翻倍。
  2. 有主键表使用简单 `watermark > last` 时，并发长事务晚提交的同水位更低主键记录被跳过漏采。
- **根因分析（Root Cause）**：
  - 无主键表缺少稳定的确定性分页锚点；有主键表缺少跨提交延迟窗口的回看与幂等覆盖机制。
- **永久修复方案（Permanent Fix）**：
  - 提交 `96d1e7b9a` 重构 `RealtimeIngestionRunner.java`：
    - **有主键模式（PK mode）**：采用有界回看窗口（bounded lookback）+ 目标表 `DO_UPDATE` Upsert 与两阶段排空，消除同水位低主键漏采且保证幂等不重复；
    - **无主键模式（Keyless mode）**：针对 PostgreSQL 源使用确定性 `ctid`/offset 分页排空同一水位全部数据；针对非 PostgreSQL 源遇单水位超 10,000 行触发明确 fail-fast `ERROR` 守卫并提示配置业务主键或切换全量快照，拒绝静默丢数。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-ingestion/pom.xml test -Dtest=RealtimeIngestionRunnerTest
  ```

---

### `KB-010`：质量规则硬编码 `LIMIT 1000` 导致大表违规行数统计截断失真（`GAP-17/39`）
- **影响范围**：`dts-platform` `QualityDatasetStatementExecutor` 与质量报告统计
- **典型现象（Symptom）**：
  - 对超过 1,000 条违规数据的大表执行数据质量核查时，质量运行结果与质量报告中违规总行数始终封顶为 `1000`，导致合格率虚高、问题规模被严重低估。
- **根因分析（Root Cause）**：
  - 旧版标准质量 SQL 生成器与执行器默认拼接了 `LIMIT 1000` 防护上限，将用于“明细抽样预览”的条数限制误加在了“违规总量统计”查询上。
- **永久修复方案（Permanent Fix）**：
  - 提交 `5f8ee964d` 移除标准质量核查 SQL 中的硬编码 `LIMIT 1000`，在 `QualityDatasetStatementExecutor.java` 中引入基于 JSqlParser 的 `LIMIT` 语法守卫与安全计数回退，确保全量精确统计违规总数，仅对异常明细样本保留受控抽样上限。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-platform/pom.xml test -Dtest=QualityDatasetStatementExecutorTest
  ```

---

### `KB-011`：并发提交标准制度附件替换产生双 `ACTIVE` 生效记录竞态（`GAP-08`）
- **影响范围**：`dts-platform` `DataStandardAttachmentService` 与 `data_standard_attachment` 表
- **典型现象（Symptom）**：
  - 两个操作员几乎同时对同一数据标准发起制度附件替换审批，或并发点击审批通过时，出现同一原附件对应两条待审替换记录或并发切换产生双 `ACTIVE` 生效附件，导致下载入口展示混乱。
- **根因分析（Root Cause）**：
  - 仅在应用内存层做“是否存在待替换记录”先查后插判断，缺乏数据库级唯一约束与行级悲观锁保护，在高并发请求下存在 TOCTOU 竞态窗口。
- **永久修复方案（Permanent Fix）**：
  - 新增 Liquibase 迁移 `20261202_12_standard_attachment_replace_unique.xml`，在 PostgreSQL 中为待审替换记录创建部分唯一索引 **`uk_std_att_pending_replace`**。
  - 在 `DataStandardAttachmentService.java` 审批切换链路引入悲观锁（`PESSIMISTIC_WRITE`）并将 `uk_std_att_pending_replace` 约束冲突优雅转译为明确的业务冲突提示（409），杜绝双 `ACTIVE` 态。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-platform/pom.xml test -Dtest=DataStandardAttachmentApprovalIsolationTest
  ```

---

### `KB-012`：回收站恢复后的资产缺失归档按钮，且重复进入回收站覆写原始恢复快照（`GAP-14`）
- **影响范围**：`dts-platform` `CatalogLifecycleControlService`、`dts-platform-webapp` `AssetLifecycleWorkbenchDrawer.tsx`
- **典型现象（Symptom）**：
  1. 资产从回收站恢复（`trash.status = 'RESTORED'`）后，界面生命周期抽屉中「归档（`ARCHIVE`）」按钮消失，用户无法对恢复后的资产再次发起归档。
  2. 已处于 `TRASHED` 态的资产若再次被误触发 `TRASH` 动作，`ON CONFLICT` 无条件覆写了 `previous_enabled` 与 `previous_lifecycle_status` 快照（被覆盖为禁用/销毁态），导致后续还原后资产无法恢复原业务状态。
- **根因分析（Root Cause）**：
  - 前端按钮渲染条件错误判断 `!workspace.lifecycle.trash` 而忽略了 `trashStatus === 'RESTORED'`；后端 `catalog_lifecycle_trash_fact` 的 upsert 语句未限定仅允许从 `RESTORED` 态覆盖写入。
- **永久修复方案（Permanent Fix）**：
  - 前端 `AssetLifecycleWorkbenchDrawer.tsx` 修正条件：当 `lifecycleStatus !== "ARCHIVED" && (!trashStatus || trashStatus === "RESTORED")` 时正常展示 `ARCHIVE` 与 `TRASH` 操作入口。
  - 后端 `CatalogLifecycleControlService.java` 在 `trash()` 写入 `catalog_lifecycle_trash_fact` 时加严 `ON CONFLICT ... DO UPDATE ... WHERE catalog_lifecycle_trash_fact.status = 'RESTORED'`，并拦截重复进入回收站请求，完整保护原始恢复快照。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-platform/pom.xml test -Dtest=CatalogLifecycleGap14And37Test
  pnpm --dir source/dts-platform-webapp test -- AssetLifecycleWorkbenchDrawer.relaxed.test.tsx
  ```

---

### `KB-013`：跨数据库表直接建模触发同名表误绑或晦涩报错（`GAP-32`）
- **影响范围**：`dts-platform` `ModelExecutionTargetSourceFence`、`ModelSpecSourceValidationAdapter` 及建模工作台前端
- **典型现象（Symptom）**：
  - 建模人员在维度建模工作台尝试直接选取位于外部数据源（非当前 dbt 执行目标库）的物理表作为模型来源时，若放行会静默解析为目标库同名表导致数据错乱；若简单阻断仅报通用错误，用户不知如何继续推进。
- **根因分析（Root Cause）**：
  - dbt 执行引擎通过单一目标数据库连接运行 SQL，只能访问目标库内的 `schema.table` 对象；跨库物理表必须先经由数据接入落地至执行目标库 ODS 层后方可参与数仓建模。
- **永久修复方案（Permanent Fix）**：
  - 在 `ModelExecutionTargetSourceFence.java` 与 `ModelSpecSourceValidationAdapter.java` 中固化跨源目标围栏错误码 **`MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET`**，并返回结构化 State-Pull 修复指引 `SuggestedIngestionAction`（携带 `sourceDataSourceId`、`schemaName`、`tableName`、`targetDataSourceId` 及直达路由 `/foundation/data-sources/access`）。
  - 前端新增 `SuggestedIngestionActionButton.tsx` 组件，在校验提示旁提供一键跳转数据接入并预填源表参数的引导动作。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-platform/pom.xml test -Dtest=ModelSpecSourceValidationAdapterTest
  pnpm --dir source/dts-platform-webapp test -- SuggestedIngestionActionButton.test.tsx
  ```

---

### `KB-014`：运维监控抓取 `dts-admin` `/management/metrics/**` 报 401/403 及默认端口漂移（`GAP-22`）
- **影响范围**：`dts-admin` `SecurityConfiguration`、`dts-platform` `OpsSystemMonitorService`
- **典型现象（Symptom）**：
  - 平台端 `/ops/overview`「资源与性能监控」页签中，`dts-admin`、`dts-ingestion`、`dts-dataservice` 健康探测或 JVM 指标采集持续失败（HTTP 401/403 或连接拒绝 `Connection refused`），误触发服务不可用告警。
- **根因分析（Root Cause）**：
  - `dts-admin` 默认未对内部服务令牌放行 `/management/metrics` 只读访问（同时又不能对公网/未认证请求匿名放行）；
  - `OpsSystemMonitorService` 历史默认端口常量与实际容器端口（`dts-ingestion:8083`、`dts-dataservice:8084`）存在漂移。
- **永久修复方案（Permanent Fix）**：
  - 提交 `0e0df46c8` 在 `dts-admin` `SecurityConfiguration.java` 中保持 `/management/metrics/**` 强鉴权（匿名与非法令牌均返回 401，非 `GET` 写方法仍被拦截），仅允许持有合法内部服务认证头的调用方执行 `GET` 只读采集。
  - 修正 `OpsSystemMonitorService.java` 默认服务端口为 `dts-ingestion:8083`、`dts-dataservice:8084`，并将自定义告警自动恢复切换为按规则活跃查询 + `targetFilter` + `windowMinutes` 环形缓冲窗口。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-admin/pom.xml test -Dtest=AdminMetricsSecurityTest
  mvn -f source/dts-platform/pom.xml test -Dtest=OpsSystemMonitorAndAlertGap22Test
  ```

---

### `KB-015`：`dts-analytics` 查询 Oracle / SQL Server 外部数据源因 `LIMIT` 语法报 SQL 错误（`GAP-24`）
- **影响范围**：`dts-analytics` `SqlDialectHelper` 及外部异构数据源直连探索/大屏查询
- **典型现象（Symptom）**：
  - 在 BI 探索分析或大屏卡片绑定 Oracle 或 SQL Server 外部数据源执行带分页/行数上限的查询时，底层数据库报错 `ORA-00933: SQL command not properly ended`（Oracle）或 `Incorrect syntax near 'LIMIT'`（SQL Server）。
- **根因分析（Root Cause）**：
  - 历史查询封装直接向所有 JDBC 数据源拼接 PostgreSQL 风格的 `LIMIT N [OFFSET M]` 子句，未按目标数据库引擎方言适配分页语法。
- **永久修复方案（Permanent Fix）**：
  - 提交 `c6fcc9eab` 新增 `source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/SqlDialectHelper.java`，按数据源引擎自动生成对应分页子句：
    - PostgreSQL / 达梦 / 人大金仓 / openGauss / MySQL：`LIMIT N [OFFSET M]`；
    - Oracle：`FETCH FIRST N ROWS ONLY`（或偏移量标准子句）；
    - SQL Server：`SELECT TOP (N) * FROM (<sql>) _dts_lim`（含偏移量兼容分页）。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-analytics/pom.xml test -Dtest="*Dialect*,MbqlToSqlServiceTest"
  ```

---

### `KB-016`：Airflow 多数据源读取器缺少商用 JDBC 驱动导致同步任务失败
- **影响范围**：`dts-platform` `ConnectorRegistryService`、`dts-ingestion`、`dts-airflow` 调度工作器
- **典型现象（Symptom）**：
  - 配置达梦 DM8、人大金仓、Oracle 等异构数据库采集任务并交由 Airflow 执行时，任务日志报 `ClassNotFoundException: dm.jdbc.driver.DmDriver` 或 `No suitable driver found`，测试连接或离线调度同步失败。
- **根因分析（Root Cause）**：
  - 商用/闭源数据库 JDBC 驱动受授权协议限制无法直接打入开源镜像，若未按规范挂载至宿主机共享驱动目录并同步映射给 `dts-platform`、`dts-ingestion` 与 `dts-airflow` 容器，会导致连接器与运行器类路径缺失。
- **永久修复方案（Permanent Fix）**：
  - 统一由甲方授权获取正式 JDBC 驱动 JAR，放置于部署目录共享驱动路径（`services/jdbc/`，挂载至容器 `/opt/dts/jdbc` 及 `services/dts-platform/drivers`），并在平台端 `/foundation/jdbc-drivers` 登记元数据。
  - 提交 `b226dfb35` 在 `ConnectorRegistryService.java` 中完善多数据库驱动策略绑定与已安装驱动状态检测，提前在配置阶段提示缺失驱动，杜绝运行期盲跑失败。
- **验证命令（Verification Command）**：
  ```bash
  mvn -f source/dts-platform/pom.xml test -Dtest=ConnectorRegistryServiceTest
  # 现场部署后验证驱动挂载：
  # ls -la /data/dts-stack/services/jdbc/
  ```

---

## 3. 新增部署/运维问题登记模板（现场持续扩充用）

> 现场部署、升级及质保期每出现 1 项新问题，须由运维/研发工程师在解决后 2 个工作日内按本模板追加至问题库，并严禁使用 `docker cp` 或容器内手改代码作为“解决方案”。

```markdown
### `KB-XXX`：<问题一句话标题>
- **影响范围**：<受影响服务 / 版本 / 宿主机架构>
- **典型现象（Symptom）**：<精确错误日志、状态码或界面表现>
- **根因分析（Root Cause）**：<已定位的底层原因，禁止猜测>
- **永久修复方案（Permanent Fix）**：<Git 提交 SHA / 配置与源码路径 / 正式构建重出包说明>
- **验证命令（Verification Command）**：<可重复执行的校验命令及预期 PASS 输出>
```
