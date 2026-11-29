# Sprint-110：第三方主数据接口与独立数据服务

**时间**：2026-11
**状态**：IN_PROGRESS。F1～F5 已有 84.99 主数据字段实测、接口联调和外部应用开通走查。F6～F8 已纳入 `fd3523ea6` 的 1120 正式镜像；现有环境升级、真实数据 API 调用和 25.38 验收仍需分别复核。见[集成验收证据](it/README.md)。
**类型**：Implementation + Architecture
**目标**：第三方系统使用 DTS 发放的令牌，从登记的服务器 IP 调用 `/openapi/mdm/v1/depts|users`，拿到的字段、过滤和错误返回与《DTS 主数据接口接入指南》一致；dts-admin 或 dts-platform 停机时，对外接口仍能用最后一份数据继续提供服务。

## 背景与价值

- 本期新增承接全平台统一部门编码的剩余范围。F10 将组织和人员编码、部门授权及对外主数据消费放在同一次联合验收中，升级和回退另行演练。

- 外部应用系统需要从 DTS 获取组织、部门、人员数据。接口说明见 `docs/intergration/mdm/DTS主数据接口接入指南.md/.docx`（V1.0 草案）。字段依据院方《主数据接口文档（正式版）》表 3、表 4。
- 2026-11-16 复核结论：文档中的接口在代码中不存在；底层数据有 7 处与文档不一致；平台缺外部应用身份、接口授权、IP 白名单、按调用方限流和统一错误码。复核详见账本。
- 用户要求：外部调用不能受 platform 故障影响，**服务之间不能耦合过重**。
- 关联需求：Sprint109 F1/S8/T05（PG-112，[S10DC-358](https://jira.yuzhicloud.com/browse/S10DC-358)）"面向其他应用的实际数据交换联调"。Sprint109 只做静态界面，本 Sprint 负责后台实现。

## 架构决策记录 (ADR)

| # | 决策点 | 选择 | 理由 | 影响 |
|---|---|---|---|---|
| ADR-1 | 对外服务放在哪里 | 新建 `dts-dataservice`，独立容器、独立数据库 `dts_dataservice` | platform 越来越大，外部调用不能被它拖住；也不能反过来占用 platform 的连接池 | 新增镜像、compose 服务、库、Traefik 路由、交付和升级步骤 |
| ADR-2 | 服务之间怎么交互 | **不跨服务读写数据库**。只通过带版本号的内部接口交互；消费方保存本地快照，提供方停机时继续用最后一份 | 用户要求低耦合；表结构变化不会波及别的服务 | dataservice 不读 `dts_admin`、`dts_platform` 库 |
| ADR-3 | 组织、人员字段由谁换算 | **dts-admin**（数据的所有者）在内部接口里按对外文档的字段输出；dataservice 只保存和过滤，不做业务换算 | 换算规则跟着数据走，避免两处各写一套（A4） | admin 新增 `/api/internal/open-mdm/v1/*` |
| ADR-4 | 内部调用认证 | 复用 admin 现有的服务间令牌：请求头 `X-DTS-Service` + `X-DTS-Service-Token`，按服务配置 `DTS_<SERVICE>_TO_ADMIN_TOKEN` | 已有机制，不另造（A4） | admin `trusted-services` 新增 `dts-dataservice`，令牌变量 `DTS_DATASERVICE_TO_ADMIN_TOKEN`（按现有 `<生产者>_TO_ADMIN_TOKEN` 命名） |
| ADR-5 | 外部应用、令牌、授权归谁 | **dts-dataservice 自己管理**：外部应用、令牌、接口授权、IP 白名单、限额、调用统计 | 调用链路只依赖 dataservice 自己的库；platform 不在链路上 | platform 现有的 `svc_token`、`/openapi/{code}` **保留但不再扩展**，后续迁入 dataservice（另立 Sprint），避免长期两套令牌。**2026-11-17 已由 [F6](features/F6-对外接口合并为一套/README.md) 合并**（原 Sprint111，2026-11-18 并入本 Sprint）：数据接口改走 dataservice `/openapi/data/v1/<编码>`，旧入口返回 410，个人令牌不再能对外调用 |
| ADR-6 | 审计 | dataservice 先把审计事件写进本库的待发送表，后台任务补送 dts-admin `/api/audit-events`；新动作在 admin 审计资源字典登记（D2） | admin 宕机不阻塞调用，审计也不丢 | admin 增加审计字典 changelog |
| ADR-7 | 身份证号 | **不提供**（2026-11-16 用户确认）。admin 内部接口不输出，dataservice 不保存；对外字段保留但固定为 `""` | 不对外传身份证号，从源头消除泄露面；保留字段方便第三方沿用院方格式的解析代码 | 接入指南已改 |
| ADR-10 | 管理端登录 | 复用 DTS 统一登录（Keycloak 客户端 `dts-system`）。浏览器中保存的是 platform 签发的会话令牌，只有 platform 能验证，所以管理接口沿用 analytics 的做法：经 Traefik `platform-forward-auth` 验证，dataservice 读取 `X-DTS-User`、`X-DTS-Roles`、`X-DTS-Permissions` | 不另建登录；与现有模块一致 | 仅管理页面依赖 platform 在线；**对外接口不经过 forward-auth，不依赖 platform**。管理路由必须先清除客户端自带的 `X-DTS-*` 请求头，防止伪造 |
| ADR-11 | 调用限额 | 默认不限制；每个外部应用可选设置"每秒上限"，留空表示不限制；不设每日上限；调用次数照常统计 | 局域网内不需要按配额收费或防攻击；保留一个可选开关，用来在某个系统程序出错、循环调用时临时止损，不必改代码或重启 | 接入指南已改：429 只在单独设置上限后才会出现 |
| ADR-8 | 启动依赖 | dataservice 只依赖 `dts-pg`，不等 admin、platform 健康后再启动 | 低耦合；快照为空时返回 503，不阻塞启动 | 首次部署时快照为空，要等第一次同步完成 |
| ADR-9 | 共用代码 | 只共用 `dts-common` 里的纯工具（密级换算、客户端 IP 解析 `IpAddressUtils`），不共用实体和表 | 库级依赖可控，运行时不耦合 | — |

领域不变量自检（domain-dts）：A3/A4 不另造平行实现（ADR-3/4/5 已说明）；D2 审计字典登记（ADR-6）；D3 客户端 IP 一律走 `IpAddressUtils.resolveClientIp`；D6 令牌只存摘要，不明文落库；D4 权限矩阵粒度依赖已在 F3 标注。

## 端到端契约链 (Vertical Slice)

```
第三方系统 ─HTTPS─► Traefik  Host(${HOST_API}) && PathPrefix(/openapi/mdm)
                     │
                     ▼
              dts-dataservice ── 认证/IP/授权/限流 ── 本库快照表 ──► JSON 响应
                     │ 定时（默认 5 分钟）                ▲
                     ▼                                    │
   dts-admin  GET /api/internal/open-mdm/v1/depts|users ─┘（服务间令牌，仅内网）
                     │
              审计：本库待发送表 ──后台补送──► dts-admin /api/audit-events
```

| 层 | 契约/落点 | 签名要点 |
|---|---|---|
| UI 入口 | 数据服务中心 → 访问令牌 → "外部应用"页签（Q1 已确认） | 新建应用、发放/作废令牌、勾选接口、维护 IP、可选每秒上限 |
| 对外 API | `GET /openapi/mdm/v1/depts`、`/users`、`/ping` | 参数 `status`、`orgCode`；响应 `{status,code,message,data}`；错误码见接入指南第 6 节 |
| 管理 API | `/dataservice/api/apps/**`（dataservice，经 `platform-forward-auth`） | 见 F3 契约 |
| 内部 API | `GET /api/internal/open-mdm/v1/depts`、`/users`（dts-admin） | 响应 `{version:"v1",generatedAt,items:[...]}`，items 字段与对外文档一致 |
| Service | admin：`OpenMdmExportService`；dataservice：`MdmSnapshotSyncService`、`OpenMdmQueryService`、`ExternalAppAccessService` | 见各 Task |
| 数据 | `dts_dataservice` 库：`ds_external_app`、`ds_app_token`、`ds_app_ip_allow`、`ds_app_api_grant`、`ds_call_counter_daily`、`ds_mdm_dept_snapshot`、`ds_mdm_user_snapshot`、`ds_snapshot_state`、`ds_audit_outbox` | 见 F2/T01、F3/T01、F4/T01 |
| 迁移 | dataservice 自带 Liquibase；admin 只加审计字典 changelog | 新库由 init/升级脚本创建 |

## 现状勘察账本 (Context Ledger)

勘察时间 2026-11-16，origin/v2.2.4 `e1fb207fb`（相关路径与本地 `12b7538d5` 无差异）。

| # | 事实 | 证据(文件:行) |
|---|---|---|
| 1 | 现有对外查询入口只有 `POST /openapi/{code}` 和 `/batch`，用 `Authorization` 或 `X-Access-Token`；没有 GET 主数据接口 | `source/dts-platform/.../web/rest/OpenApiResource.java:30-125` |
| 2 | 现有查询方法带 `@Transactional`，外部慢查询会占住 platform 连接；返回 `effectiveSql`；出错时原样返回异常信息 | `SvcApiQueryService.java`（query 方法）、`OpenApiResource.java:78-82` |
| 3 | 现有查询强制要求数据集有部门字段和密级字段，否则拒绝 | `SvcApiQueryService.buildSelectSql` |
| 4 | `svc_token` 只有 dept/level/expires/revoked 等字段，不和接口关联；令牌分个人令牌和 `service:xxx` 两类 | `domain/service/SvcToken.java`、`SvcTokenService.java:39,58` |
| 5 | 限流按接口算，只存在单个进程的内存里 | `SvcApiRateLimiter.java` |
| 6 | admin、platform 是同一 PG 实例中的两个库：`dts_admin`、`dts_platform` | `docker-compose-app.yml:90,1433` |
| 7 | admin 服务间认证：请求头 `X-DTS-Service` / `X-DTS-Service-Token`，按服务配置令牌 | `dts-admin/.../security/AdminInboundServiceAuthenticator.java:14-15`；env `DTS_INBOUND_FROM_*`（`docker-compose-app.yml:1364-1367`） |
| 8 | 审计上报入口 `/api/audit-events` 只走内网，Traefik 对外拒绝 | `docker-compose-app.yml:129-131`；`AuditIngestPreAuthenticationFilter.java` |
| 9 | 部门：`OrganizationNode` 有 dept_code/org_code/parent_code/short_name/status/sort_order/mdm_type，**没有 diepId**；时间来自 `AbstractAuditingEntity` | `dts-admin/.../domain/OrganizationNode.java:17-60` |
| 10 | 院方部门同步只在 `syncFromMdm` 写 status；本地新建部门 status 可能为空 | `OrganizationService.java:155-162` |
| 11 | 父部门缺失时挂到根节点，并清空 parentCode | `OrganizationService.java` orphanToRoot 分支（约 `:167-173`） |
| 12 | 人员：`PersonProfile` 的 person_code/account=userCode，external_id=diepId，national_id=身份证（明文），院方 sort 存进 `grade`，其余院方原始字段整包存 `attributes`（含 orgCode、partnerCodes、createTime、updateTime、securityLevel） | `MdmGatewayService.java:403-430`、`PersonProfile.java:22-86`。**2026-11-17 更正**：`person_profile` 自 4d53821ba（2026-04-18）起已无写入，院方人员实际写入 Keycloak 账号、快照 `admin_keycloak_user`，以及每次推送的导入明细 `person_import_record`（`attributes` 为院方原始字段）。导出改读后两者，见 F1/T02 |
| 13 | 人员表没有 org_code；本地新增人员没有 orgCode，要按所属部门推出 | 同上 |
| 14 | 人员有两个状态：院方主数据状态 `mdmEnabled`，DTS 账号状态 Keycloak `enabled`（新同步账号默认禁用，提交 595b18d3a） | `PersonnelImportService.java:259-270`、`AdminKeycloakUser` |
| 15 | 人员密级存为 GENERAL/IMPORTANT/CORE（对应 0/1/2）；院方 0～2 以外的数字会被当成"一般" | `dts-common/.../SecurityLevelCatalog.java:42-45,75-95` |
| 16 | 院方原始时间格式不统一（`1765057111`、`202512081765085911`），不能直接对外 | `docs/intergration/mdm/mdm-upstream-mock/src/main/resources/sample/orgs-users.json` |
| 17 | platform 路由已开 TLS（`websecure`、`tls=true`）；Traefik 已用过 `ipallowlist` 中间件 | `docker-compose-app.yml:130,1455-1462` |
| 18 | 数据服务中心页面：`ApiServicesPage.tsx`、`TokensPage.tsx`、`DataProductsPage.tsx` 等 | `source/dts-platform-webapp/src/pages/services/` |

| 19 | 部署环境 admin 和 platform 都使用 Keycloak 客户端 `dts-system`（84.99 `.env`：`OAUTH2_ADMIN_CLIENT_ID`、`OAUTH2_PLATFORM_CLIENT_ID`），realm `S10` | 84.99 `/data/dts-stack/.env`（只读核对） |
| 20 | 浏览器不持有 Keycloak 令牌：platform 签发不透明的会话令牌，存于 cookie，由 `PortalOpaqueTokenIntrospector` 从会话登记中查验 | `dts-platform/.../security/session/PortalOpaqueTokenIntrospector.java`、`PortalSessionCookieService.java:91` |
| 21 | 下游模块复用登录的现成做法：Traefik `platform-forward-auth` → `http://dts-platform:8081/api/forward-auth`，回传 `X-DTS-User/-Display-Name/-User-Id/-Roles/-Permissions/-Dept-Code/-Personnel-Level` | `services/dts-proxy/dynamic/traefik-dynamic.yml:22-36`、`ForwardAuthResource.java:29-35`；analytics 路由 `docker-compose-app.yml:644-662` |
| 22 | 84.99 测试库 `organization_node` 只有 4 个本地节点，`mdm_type` 全为空，无法据此确认院方 type 取值；25.38 当时 SSH 不通 | 2026-11-16 只读查询 |

**已关闭的问题（2026-11-16 用户确认）**：
- Q1 页面位置：在"数据服务中心 → 访问令牌"页加"外部应用"页签，不新增菜单。
- Q2 管理端登录：复用统一登录（`dts-system`），实现方式见 ADR-10。
- Q3 身份证：不提供（ADR-7）。
- Q5 限额：默认不限制，可按应用选设每秒上限（ADR-11）。
- Q6 内存：现场余量足够。
- Q4 部门 type：组织就是部门，固定输出"部门"。

**开放问题**：无。
- Q7（2026-11-16 实现时确定，2026-11-17 用户更正）：外部应用管理开放给所级管理员（`ROLE_INST_DATA_OWNER` 所级数据管理员、`ROLE_INST_LEADER` 所级领导、`ROLE_OP_ADMIN`、`ROLE_ADMIN`，与平台 `INSTITUTE_PRIVILEGED_ROLES` 相同）。原定只限 `ROLE_OP_ADMIN`，但那是内置的特殊账号，功能不能只限于它。仍属 D4 粗粒度。

## Gate Registry

| Gate | 项目 | 状态 | 证据 | 未过则关联 Task |
|---|---|---|---|---|
| G0 | 交付基线 | PARTIAL | [交付基线](it/baseline.md)（84.99 已补入带编码测试主数据并验证；25.38 未验收） | F5/T01 |
| G0 | 领域与数据画像 | PASS | 账本 #9-22；type 按用户确认固定为"部门" | - |
| G0 | 领域不变量自检 | PASS | 本文档 ADR 与自检段 | - |
| G1 | 契约链贯通 | PASS | 本文档 §端到端契约链；ADR-10 管理端认证 | - |
| G1 | 非功能预算 | PASS | `assets/nfr-budget.md`（单实例约束、资源、时效、审计送达能力） | F5/T01 |
| G3 | 发布安全 | PARTIAL | [84.99 升级及 1120 记录](it/README.md)；带 F6～F8 补差的路由、凭据与现场升级待核对 | F2/T02、F6/T06、F8/T07 |
| G4 | 可运维性 | PASS | `assets/runbook.md` | F5/T01 |
| G4 | DoD 验收 | PARTIAL | [集成验收证据](it/README.md)（84.99 字段实测与外部应用开通走查已记录；25.38 待验收） | F5/T02 |
| G0/G1 | F10 现场数据画像与升级方案 | GAP | [F10 方案](features/F10-全平台统一部门编码/README.md)，现场清单、停写条件和容量待核实 | F10/S1/T01 |
| G3 | F10 部门数据及授权迁移与回退 | GAP | [F10 发布计划](features/F10-全平台统一部门编码/assets/release-plan.md)，迁移工具和实际升退证据待完成 | F10/S3、F10/S4/T02 |

## Feature 列表

| ID | Feature | Task 数 | 优先级 | 状态 |
|---|---|---|---|---|
| [F1](features/F1-admin主数据内部接口/README.md) | dts-admin 组织人员内部接口 | 3 | P0 | IN_PROGRESS |
| [F2](features/F2-dataservice服务骨架与交付/README.md) | dts-dataservice 服务骨架与交付 | 2 | P0 | IN_PROGRESS |
| [F3](features/F3-外部应用接入控制/README.md) | 外部应用接入控制 | 4 | P0 | IN_PROGRESS |
| [F4](features/F4-主数据对外接口/README.md) | 主数据快照与对外接口 | 3 | P0 | IN_PROGRESS |
| [F5](features/F5-联调验收与文档定稿/README.md) | 联调验收与文档定稿 | 2 | P0 | IN_PROGRESS |
| [F6](features/F6-对外接口合并为一套/README.md) | 对外接口合并为一套（原 Sprint111） | 9 | P0 | IN_PROGRESS（1120 已构建，待统一数据 API 真实复验） |
| [F7](features/F7-数据产品重构/README.md) | 数据产品重构 | 6 | P1 | IN_PROGRESS（T01～T06 本机完成，1120 已构建，待完整页面验收） |
| [F8](features/F8-数据产品发布与共享/README.md) | 数据产品发布与共享（第一期：批量加成员、批量生成接口、按产品授权、审批入口占位、查询加固） | 7 | P1 | IN_PROGRESS（84.99 有首版运行记录，1120 已构建补差镜像，待升级与真实调用） |
| [F9](features/F9-用友ERP接入与API引擎重构/README.md) | 用友 ERP 接入（首期按 OPM 方式，用现有“登录换令牌”配置接入一个只读明细接口进 ODS；补齐精确内网放行、登录托管密钥与缓存隔离、401 自动清缓存重登、快照完整性和事务发布） | 4 Story / 10 Task | P0 | IN_PROGRESS（S1～S3 及 S4/T01 本机完成并补齐 legacy Compose、401 重登、预编译工具与 V0.7 Word；待 84.99 ARM64 构建部署及用友联调） |
| [F10](features/F10-全平台统一部门编码/README.md) | 承接 Sprint107/F4 剩余范围，统一组织、人员、目录和授权用码，完成存量迁移与回退 | 4 Story / 9 Task | P0 | DRAFT，升级风险高，待现场只读盘点 |

> 说明：2026-11-18 曾临时迁入的 F8（同一大屏按部门显示数据）已按用户决定整体合并至 [Sprint109/F5 大屏数据权限与跨部门快速授权](../sprint-109-202611-protocol-ui-review/features/F5-大屏数据权限与跨部门快速授权/README.md)。该项迁出后，“数据产品发布与共享”由 F9 顺排为 F8；2026-11-25 新增“用友 ERP 接入”为 F9。

**依赖顺序**：F1 与 F2 可并行 → F3/T01-T03 → F4 → F3/T04（界面）→ F5；F6 依赖 F3；F7 的“对外接口”页签依赖 F6；F8 依赖 F6、F7；F9 先发规范 V0.7（OPM 版）、申请网络与测试授权，同时本机实施 S1～S3 和集成测试。待正式包构建及获准部署后，在 84.99 核实实际容器网络、认证和快照发布，再参加 S4 联合验收。复用 Sprint 109/F2 的通用 REST 验证、目标表规则和 ERP 业务对账任务。

## 追溯矩阵 (Traceability)

F10 先核实现有部门数据和 Sprint110 的 F1/F4/F6 的实际对外消费路径，再推进统一写入、兼容迁移与严格切换。与 Sprint109/F5 共同验证部门授权和大屏范围。现有回归基线引自 `575351570`，正式升级和运行证据另行登记。

| 需求点 | Feature | 关键 Task | 验收证据位置 |
|---|---|---|---|
| 接入指南 §4 组织和部门接口 | F1、F4 | F1/T01、F4/T02 | `it/` IT-01 |
| 接入指南 §5 用户接口 | F1、F4 | F1/T01、F4/T02 | `it/` IT-02 |
| 接入指南 §3.3 令牌、§2 开通流程 | F3 | F3/T01、F3/T02、F3/T04 | `it/` IT-03 |
| 接入指南 §3.2 IP 白名单、§3.5 可选上限 | F3 | F3/T02 | `it/` IT-04 |
| 接入指南 §6 错误码 | F3、F4 | F3/T02、F4/T02 | `it/` IT-05 |
| platform 停机时对外接口可用 | F2、F4 | F4/T01 | `it/` IT-06 |
| 审计不丢 | F3 | F3/T03 | `it/` IT-07 |
| PG-112 / S10DC-358 实际数据交换联调 | F5 | F5/T02 | `it/` |
| 数据 API 与主数据共用外部应用接入（用户 2026-11-17） | F6 | F6/T01～T09 | [本机验证、正式镜像和待验收项](it/README.md#f6f8-交付状态) |
| 数据产品去原型化（用户 2026-11-18） | F7 | F7/T01～T06 | F7 README §本机验证 |
| 数据按产品批量发布、按产品授权，放行交给上层审批系统（用户 2026-11-18） | F8 | F8/T01～T07 | [F8 本机实现与验证](features/F8-数据产品发布与共享/README.md#2026-11-19-本机实现与验证) |
| 用友 ERP 只读明细接入（PG-107 / S10DC-353） | F9 | F9/S1～S4（10 Task） | [F9 方案与验收安排](features/F9-用友ERP接入与API引擎重构/README.md) |
| Sprint107/F4 R36–R44 全平台统一部门编码 | F10 | F10/S1～S4（9 Task） | [原需求追溯](features/F10-全平台统一部门编码/README.md#原需求追溯) · [待验收记录](it/README.md#f10-全平台统一部门编码验收状态) |

## 完成标准

- [ ] 对照接入指南逐个字段的契约测试全部通过（admin 输出端、dataservice 消费端各一套，共用同一份样例 JSON）。
- [ ] 管理员在页面上能完成：新建应用 → 发放令牌 → 勾选接口 → 登记 IP，并有四态截图。
- [ ] 在 25.38 上用真实令牌从登记 IP 调用成功；从未登记 IP、错误令牌、未授权接口、设置每秒上限后的超限调用，分别得到文档里的错误。
- [ ] 停掉 dts-platform 和 dts-admin 后，对外接口仍返回最后一份数据；恢复后自动同步。
- [ ] 四个阶段分别有证据：源码/测试、正式构建/交付包、容器部署、真实联调。
- [ ] F10 完成存量与授权对账、ARM64 离线升级和回退演练，以及证书登录和外部消费者验收。验收证据按 F10 单独记录。

## 非目标

- ~~不迁移 platform 现有的 `/openapi/{code}` 和 `svc_token`（ADR-5，另立 Sprint）。~~ 2026-11-17 用户要求合并，已由 F6 完成。
- 不做业务主数据（物资、设备等）模块 dts-mdm。
- 不做变更推送、增量接口、达梦备份。
- 不提供身份证号（ADR-7）。
- 不设每日调用上限（ADR-11）。
