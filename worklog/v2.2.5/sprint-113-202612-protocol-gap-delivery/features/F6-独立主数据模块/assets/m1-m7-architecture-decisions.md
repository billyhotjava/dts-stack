# V225-F6：M-1～M-7 架构决策记录（ADR）与分阶段切换回退方案

- **范围**：承接 Sprint 112 F1/S1（T01–T04），明确独立主数据模块 `dts-mdm` 的服务边界、数据归属、State-Pull 接口契约及零停机切换/按行回退策略。
- **状态**：独立服务已纳入正式发布并验证容器启动。M-7 记录 S6 组织人员查询的边界。业务主数据在 S8–S13 扩展，见 [通用主数据管理子系统设计](master-data-management-design.md)。
- **2026-12-06 修订**：用户确认组织、部门、人员及其维护审批继续由 `dts-admin` 管理。M-2 的组织人员写入归属、M-6 的目录切向和第四节阶段 C 改为“已具备能力、默认不启用”，仅在另行确认的切换窗口执行；`dts-mdm` 现阶段的权威数据为业务主数据（S8–S13）。

---

## 一、M-1～M-7 架构决策定稿

| # | 决策点 | 结论 | 关键约束与依据 |
|---|---|---|---|
| **M-1** | 模块形态 | 独立 Spring Boot 3.4.5 / Java 21 服务 `dts-mdm`（端口 `8089`），独立容器与独立数据库 `dts_mdm`，仅依赖 `dts-pg` 与 `dts-common` | 严格禁止导入 `dts-admin` / `dts-platform`（已由 `DependencyIsolationTest` 强制守护）；`dts-mdm` 停机绝不阻塞任何其他服务启动。 |
| **M-2** | 数据归属 | 组织（`mdm_organization`）、人员（`mdm_person`）、院方原始推送明细（`mdm_person_import_detail`）、来源与维护权、变更日志（`mdm_change_log`）归 `dts-mdm`；登录账号（`admin_keycloak_user`）、角色、三员审批与 Keycloak 同步留在 `dts-admin` | 取代原 D-F3-01 中“以 `dts-admin` 为组织人员唯一事实源”的部分；同一主数据实体只由单一服务写入。 |
| **M-3** | 人员与账号分离 | 人员以 `person_code` 为主业务标识；`account` 为可空且大小写不敏感唯一的关联字段；无登录账号人员可独立存在；三员与服务账号仅留在 `dts-admin`，不写入 `mdm_person` | 解决“有人员无账号、三员非人员、只差大小写编码在 Keycloak 冲突”的历史混淆。历史冗余表 `person_profile` 建议在存量搬迁与窗口期结束后**删除**（不恢复为人员表）。 |
| **M-4** | 服务间交互（纯 State-Pull） | 零跨库读写、零新增消息中间件；`dts-mdm` 维护全局单调递增 `change_seq`（`mdm_change_log`），消费方通过版本化 HTTP 接口按快照或 `afterSeq` 游标增量拉取并在本地缓存快照 | 提供方短暂不可用时，各消费方继续服务最后一份校验通过的本地快照（`dts-dataservice` 与各业务目录客户端互不阻塞）。 |
| **M-5** | 对外导出数据源 | `/api/internal/open-mdm/v1/depts` 与 `/api/internal/open-mdm/v1/users` 保持与 `dts-admin` **字节级一致**的 JSON 结构、字段顺序、密级映射、祖先 `orgCode` 继承与时区格式（`Asia/Shanghai`），严禁输出 `identityCard`（ADR-7） | `dts-dataservice` 通过可选配置 `dts.mdm.base-url`（环境变量 `DTS_MDM_BASE_URL`）平滑切换，默认空值保持 `dts-admin` 路径零破坏。 |
| **M-6** | 业务服务读目录 | 过渡期：业务服务（`dts-platform` / `dts-analytics` / `dts-ingestion`）可保持先经 `dts-admin` 兼容代理或按 F5 收拢的统一目录客户端逐步切向 `dts-mdm`；账号/角色/权限仍读 `dts-admin` | 当 `dts-mdm` 停机时：已建立会话按本地缓存与 JWT 声明继续有效；登录链路不因 `dts-mdm` 不可用失败。 |
| **M-7** | 审批与界面 | 管理端的组织机构、用户管理和调部门审批继续沿用现有入口与流程。经 S4/S5 启用写路由后，审批通过调用 `dts-mdm` 内部写接口，由 `dts-admin` 消费 `change_seq` 同步 Keycloak。平台端在现有「数据治理」分组下新增「主数据管理」，首期提供组织机构和人员目录查询。 | 2026-12-06 用户确认平台入口。S6 读取现行 `dts-admin` 组织和人员目录，按授权提供只读查询，继续沿用三员职责和管理端权限。[S6](../stories/S6-平台主数据查询/README.md) |

---

## 二、数据归属与读写方矩阵（S1/T01 + S1/T02）

| 数据域 | 权威表（`dts_mdm`） | 写入方 | 消费方（State-Pull） | 维护权守卫规则 |
|---|---|---|---|---|
| 组织主数据 | `mdm_organization`（`LOWER(dept_code)` 全局唯一） | 院方 MDM 同步（`/api/internal/mdm/v1/mdm-sync`）、本地维护（`/api/internal/mdm/v1/orgs`） | `dts-dataservice`、`dts-admin`、`dts-platform`、`dts-analytics`、`dts-ingestion` | `LOCAL` 来源永不被 MDM 覆盖；`LOCAL` 维护权仅在 MDM 显式推送启用状态时交回 `MDM`，缺失/未知/停用状态绝不夺权。 |
| 人员主数据 | `mdm_person`（`person_code` 唯一；`account` 可空且 `LOWER(account)` 唯一） | 院方 MDM 同步、本地维护与审批回调（`/api/internal/mdm/v1/persons`） | `dts-dataservice`、`dts-admin`（账号与 Keycloak 投影）、业务目录 | 同上；MDM 显式停用时 `mdm_enabled=0` 并将 `maintenance_owner` 交予 `LOCAL` 以便 DTS 本地调岗。 |
| 院方原始明细 | `mdm_person_import_detail` | `dts-mdm` 院方同步与存量搬迁 | `dts-mdm` Open-MDM 导出（补齐 `diepId`/`sort`/`partnerCodes`/`securityLevel`，过滤 `identityCard`） | 只追加留痕，不向外部暴露身份证号。 |
| 变更游标日志 | `mdm_change_log`（`change_seq BIGSERIAL`） | `dts-mdm` 每次组织/人员写操作同事务原子追加 | `dts-admin`（按 `afterSeq` 同步 Keycloak）、其他增量消费方 | 严格单调递增，支持按 `entityType=DEPT\|PERSON` 与 `limit` 分页拉取。 |
| 迁移按行台账 | `mdm_migration_row_log` | `MdmStockMigrationService` | `bin/dts-mdm-migrate.sh` 审计与按行回退 | 记录每行迁移前原状态与迁移后基线状态，回退时逐行比对，业务已修改行自动跳过。 |

---

## 三、内部 HTTP 契约总览（S1/T03）

所有 `/api/internal/**` 接口均由 `ServiceTokenAuthFilter` 采用常量时间校验 `X-DTS-Service` + `X-DTS-Service-Token`；`/management/health` 保持公开且仅检查 `dts_mdm` 自有库连接。

1. **Open-MDM v1 State-Pull 导出与增量游标**
   - `GET /api/internal/open-mdm/v1/depts`：全量部门导出，与 `dts-admin` 契约字节级一致。
   - `GET /api/internal/open-mdm/v1/users`：全量人员导出，与 `dts-admin` 契约字节级一致（无 `identityCard`）。
   - `GET /api/internal/open-mdm/v1/changes?afterSeq={seq}&limit={n}&entityType={DEPT|PERSON}`：返回 `{version, generatedAt, afterSeq, nextSeq, latestSeq, hasMore, count, items}`。
2. **内部主数据维护与院方接入**
   - `GET / POST /api/internal/mdm/v1/orgs`，`GET / PUT /api/internal/mdm/v1/orgs/{deptCode}`
   - `GET / POST /api/internal/mdm/v1/persons`，`GET / PUT /api/internal/mdm/v1/persons/{personCode}`
   - `POST /api/internal/mdm/v1/mdm-sync`：院方 MDM 批次接入（先组织后人员，返回应用/受保护跳过/无效明细与最新 `latestChangeSeq`）。
3. **存量搬迁、对账与按行回退**
   - `POST /api/internal/mdm/v1/migration/import`（支持 `dryRun=true/false`，批次内或库内冲突时整批阻断不落库）
   - `POST /api/internal/mdm/v1/migration/reconcile`（逐条核对组织数、人员数与关键字段，返回 `matched` 与 `diffs`）
   - `POST /api/internal/mdm/v1/migration/rollback`（按 `batchId` 先人员后组织逆序按行回退；已发生业务修改的行标记 `SKIPPED_MODIFIED` 并保留业务数据）

---

## 四、分阶段切换与回退操作手册（S1/T04 + S5/T01）

### 阶段 A：只读影子比对（零风险）
1. 启动 `dts-mdm` 并完成 Liquibase 建库，保持所有消费方默认配置（`DTS_MDM_BASE_URL` 留空）。
2. 从 `dts_admin` 导出存量快照 JSON，先执行预演再导入并对账：
   ```bash
   export DTS_MDM_TOKEN="<dts-mdm-cli-token>"
   bin/dts-mdm-migrate.sh import --file ./stock-export.json --batch-id stock-20261202 --dry-run
   bin/dts-mdm-migrate.sh import --file ./stock-export.json --batch-id stock-20261202
   bin/dts-mdm-migrate.sh reconcile --file ./stock-expected.json
   ```
3. 对比 `dts-admin` 与 `dts-mdm` 的 `/api/internal/open-mdm/v1/depts` 和 `/users` 输出，确认零差异后再进入阶段 B。
4. **回退方式**：直接停止 `dts-mdm` 或执行 `bin/dts-mdm-migrate.sh rollback --batch-id stock-20261202`，`dts-admin` 与所有业务服务零影响。

### 阶段 B：切换 `dts-dataservice` 对外数据源
1. 为 `dts-dataservice` 配置环境变量 `DTS_MDM_BASE_URL=http://dts-mdm:8089` 与 `DTS_MDM_SERVICE_TOKEN=<token>` 并重启 `dts-dataservice`。
2. 验证 `/openapi/mdm/v1/depts` 与 `/openapi/mdm/v1/users` 数据、字段顺序、`X-Data-As-Of` 与切换前完全一致；模拟停用 `dts-admin` 确认对外查询仍持续可用。
3. **回退方式**：清空 `DTS_MDM_BASE_URL` 并重启 `dts-dataservice`，立即恢复从 `dts-admin` 拉取，无需改库。

### 阶段 C：写入迁入与全量消费方切换（后续集成窗口）
1. 院方 MDM 推送与 `dts-admin` 审批执行回调切至 `dts-mdm` 写接口，`dts-admin` 按 `change_seq` 增量同步 Keycloak。
2. `dts-platform`、`dts-analytics`、`dts-ingestion` 逐个切向 `dts-mdm` 目录只读接口。
3. **按行回退方式**：
   ```bash
   bin/dts-mdm-migrate.sh rollback --batch-id stock-20261202 --dry-run
   bin/dts-mdm-migrate.sh rollback --batch-id stock-20261202
   ```
   - 未经业务修改的迁移行自动删除（新增行）或恢复迁移前状态（更新行）；
   - 迁移后已被业务修改的行自动跳过并在输出中列出 `SKIPPED_MODIFIED` 清单，防止误覆盖生产业务数据。
   - 搬迁回退与整包回退解耦，互不强制绑定。
