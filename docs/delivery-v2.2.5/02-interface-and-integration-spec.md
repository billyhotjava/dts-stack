# DTS 数据管理平台 v2.2.5 集成接口说明与外部系统联调台账

- **对应协议事项**：`2.4.1-8`（`T088` / `PG-095`，集成接口说明）；覆盖 `PG-046`～`PG-049`（开放数据服务四类扩展与三格式）、`PG-092`（数据标准与交换口径）、`PG-107`（ERP 用友 OPM）、`PG-108`（PLM）、`PG-109`（QMIS）、`PG-110`（线下多格式业务数据）、`PG-111`（一体化平台人员/组织主数据）、`PG-112`（第三方应用对外数据交换）、`PG-136`～`PG-139`（多系统 SSO/外部待办/需求反馈/报表通知）、`PG-066`（PKI/CA 与 USBKey 真机登录）
- **源码与基线版本**：`v2.2.5 @ b226dfb35`（仓库分支 `v2.2.5`）
- **编制与刷新日期**：2026-12-03

> **四阶段诚实交付边界声明**
> - **阶段 1（源码、接口规范与本机离线契约测试）**：截至 `v2.2.5 @ b226dfb35`，本文所列全部对外 OpenAPI 网关端点、企业级连接器配置、内部 State-Pull 服务接口与离线契约单测均已基于真实源码核验并完成阶段 1 验证。
> - **阶段 2–3（远程鲲鹏 ARM64 正式构建与 `/data/dts-stack` 容器部署）**：**未执行 / PENDING**。
> - **阶段 4（真实外部系统真机联调与签字验收）**：**未执行 / PENDING**。ERP 真实账套、PLM/QMIS 真实环境、一体化平台、真实第三方消费系统、目标 SSO 系统与真机 USBKey 联调均须在甲方提供外部环境后实测取证并签字归档，严禁将离线契约测试等同于现场联调通过。

---

## 1. 对外开放数据服务接口规范（`dts-dataservice`，`PG-046`～`PG-049`, `PG-095`, `PG-112`）

`dts-dataservice` 作为平台唯一受控对外开放数据网关（独立进程、独立数据源、支持 `docker-compose.ha.yml` 无状态多副本扩展），对外统一暴露 `/openapi/**` 路径，并通过内部 HTTP State-Pull 协议调用 `dts-platform` / `dts-admin`（或可选 F6 `dts-mdm`）。

### 1.1 统一鉴权与安全管道（`OpenApiAccessFilter.java`）

所有 `/openapi/**` 请求（`/openapi/mdm/v1/ping` 连通性探针除外）均强制经过 4 级顺序拦截与六要素集中审计记录：
1. **Token 校验（HTTP 401 `TOKEN_INVALID`）**：校验请求头 `Authorization: Bearer <token>`，通过 SHA-256 哈希在 `AccessCache` 中匹配有效且未过期的外部应用令牌（不落明文令牌）。
2. **来源 IP 白名单校验（HTTP 403 `IP_NOT_ALLOWED`）**：通过 `IpAddressUtils.resolveClientIp` 解析真实源 IP，校验是否在应用允许 IP/CIDR 白名单内。
3. **API 授权与写权限校验（HTTP 403 `API_NOT_AUTHORIZED` / `FORBIDDEN`）**：校验应用是否已获授目标接口编码（`mdm.depts`、`mdm.users`、`metadata.assets`、`metadata.columns`、`dict.codes`、`dict.items`、`data.<code>`）；调用 `/write` 受控写入时，须额外满足应用授权级 `ds_app_api_grant.allow_write=true` 与平台发布级 `svc_api.allow_write=true` 双重开关。
4. **应用级限流与密级上限（HTTP 429 `RATE_LIMITED` / HTTP 403 `LEVEL_NOT_ALLOWED`）**：按应用执行 `AppRateLimiter` QPS 频控，并将应用最高密级 `maxLevel` 透传至 `dts-platform` 执行表/行级密级截断与动态列脱敏；全部调用结果（含源 IP、目标 IP、耗时、行数、错误码）写入集中审计。

### 1.2 统一错误码契约（核验自 `OpenApiError.java`）

所有错误响应均返回固定中文提示（严禁向外部消费方泄露内部堆栈或 SQL 明细）：

| 错误码（`code`） | HTTP 状态码 | 固定响应消息（`message`） | 触发场景 |
|---|---|---|---|
| `PARAM_INVALID` | `400` | 请求参数不正确 | 非法 UUID、分页 `size` 超出 `1..200` 或 `page < 0`、请求体 JSON 结构错误或 `write` 缺少 `row`/`rows` |
| `TOKEN_INVALID` | `401` | 无效令牌或令牌已过期 | 缺少、格式错误、已吊销或已过期的 Bearer Token |
| `IP_NOT_ALLOWED` | `403` | 调用方 IP 不在白名单内 | 源 IP 不在外部应用白名单内 |
| `API_NOT_AUTHORIZED` | `403` | 该令牌未开通此接口 | 应用未获授目标 `apiCode` |
| `FORBIDDEN` | `403` | 该应用未开通此接口的写入权限 | 调用 `/write` 但 `ds_app_api_grant.allow_write != true` |
| `LEVEL_NOT_ALLOWED` | `403` | 接口密级高于应用允许的最高密级 | 目标接口/资产密级或请求参数 `maxLevel` 超过应用配置的 `maxLevel` 上限 |
| `NOT_FOUND` | `404` | 接口不存在 | API 编码不存在或未处于 `PUBLISHED` 状态 |
| `METHOD_NOT_ALLOWED` | `405` | 不支持的请求方法 | 使用非约定 HTTP 方法调用 |
| `API_NOT_READY` | `409` | 接口尚未配置完成，请联系 DTS 管理员 | 已发布 API 未绑定有效数据集或未配置可写字段白名单 |
| `RATE_LIMITED` | `429` | 超过调用上限，请稍后重试 | 触发应用级 QPS 频控上限 |
| `INTERNAL_ERROR` | `500` | DTS 内部错误 | 网关内部未预期异常 |
| `SERVICE_UNAVAILABLE` | `503` | 服务暂不可用，请稍后重试 | 下游 `dts-platform` 不可达或超时（注意：不影响本地 MDM 快照端点） |

### 1.3 开放接口端点总清单

| 类别 | 方法与外部路径 | 授权编码（Grant） | 输出格式（`?format=` / `Accept`） | 内部转发路由 | 源码位置 |
|---|---|---|---|---|---|
| 连通性探针 | `GET /openapi/mdm/v1/ping` | 无需令牌 | `JSON` | 网关本地响应 | `OpenMdmResource.java` |
| 组织主数据查询 | `GET /openapi/mdm/v1/depts?status=&orgCode=` | `mdm.depts` | `JSON`（附 `X-Data-As-Of`） | 网关本地只读快照表 | `OpenMdmResource.java` |
| 人员主数据查询 | `GET /openapi/mdm/v1/users?status=&orgCode=` | `mdm.users` | `JSON`（附 `X-Data-As-Of`） | 网关本地只读快照表 | `OpenMdmResource.java` |
| 数据 API 单次查询 | `POST /openapi/data/v1/{code}` | `data.{code}` | `JSON` / `XML` / `CSV` | `POST /api/internal/data-api/v1/{code}/query` | `OpenDataResource.java` |
| 数据 API 批量查询 | `POST /openapi/data/v1/{code}/batch` | `data.{code}` | `JSON` / `XML` / `CSV` | `POST /api/internal/data-api/v1/{code}/batch` | `OpenDataResource.java` |
| 受控数据更新（默认关闭） | `POST /openapi/data/v1/{code}/write` | `data.{code}` + `allowWrite=true` | `JSON` | `POST /api/internal/data-api/v1/{code}/write` | `OpenDataResource.java` |
| 资产元数据查询 | `GET /openapi/metadata/v1/assets?keyword=&domain=&dept=&maxLevel=&page=&size=` | `metadata.assets` | `JSON` / `XML` / `CSV` | `GET /api/internal/metadata/v1/assets` | `OpenMetadataResource.java` |
| 字段元数据查询 | `GET /openapi/metadata/v1/assets/{id}/columns?maxLevel=` | `metadata.columns` | `JSON` / `XML` / `CSV` | `GET /api/internal/metadata/v1/assets/{id}/columns` | `OpenMetadataResource.java` |
| 数据字典目录查询 | `GET /openapi/dict/v1/codes?keyword=` | `dict.codes` | `JSON` / `XML` / `CSV` | `GET /api/internal/dict/v1/codes` | `OpenDictResource.java` |
| 数据字典码项查询 | `GET /openapi/dict/v1/codes/{code}/items?includeDisabled=` | `dict.items` | `JSON` / `XML` / `CSV` | `GET /api/internal/dict/v1/codes/{code}/items` | `OpenDictResource.java` |

### 1.4 分项接口契约细则（核验自 `v2.2.5 @ b226dfb35`）

#### （1）JSON / XML / CSV 三格式协商（`OpenApiFormat.java`、`SimpleXml.java`、`SimpleCsv.java`）
- **优先级**：查询参数 `?format=json|xml|csv` 严格优先于 HTTP 请求头 `Accept`（`application/json`、`application/xml`、`text/csv`）；未指定时默认 `JSON`。
- **编码与转义规范**：统一 `UTF-8`；CSV 严格遵循 RFC 4180（含逗号/换行/双引号字段自动双引号包裹与 `""` 转义，支持中文表头）；XML 输出良构根元素并完整转义 `& < > " '`；空值保留列位不发生列偏移。

#### （2）数据 API 查询、批量查询与受控写入（`OpenDataResource.java` + `SvcApiQueryService.java`）
- **单次查询 `POST /openapi/data/v1/{code}`**：请求体为 JSON Object（参数键值对）；在 `dts-platform` 执行 `DatasetRowColumnPolicyEvaluator` 密级过滤、行过滤规则与动态列脱敏后返回。
- **批量查询 `POST /openapi/data/v1/{code}/batch`**：请求体为 JSON Array（单次上限 `BATCH_MAX`），逐条应用密级与脱敏后汇总返回 `{ count, maskedColumns, results: [{ index, data }] }`。
- **受控写入 `POST /openapi/data/v1/{code}/write`**：
  - 请求体须为 JSON Object，包含可选 `mode`（非空字符串，如 `insert`/`update`/`upsert`）及至少一项 `row`（JSON Object）或 `rows`（非空 JSON Object 数组）；
  - **四重安全守卫**：① 应用授权级 `ds_app_api_grant.allow_write = true`（`20261202_01_app_write_grant.sql`）；② 平台发布级 `svc_api.allow_write = true` 与 `writable_columns_json` 可写字段白名单（`20261202_08_data_api_write_policy.xml`）；③ **行级 `data_level` 保护**：在 `SvcApiQueryService.write(...)` 中依据 `caller.maxLevel()` 构建 `DataLevelSqlHelper` 谓词，既限制 `UPDATE` 只能命中密级不高于应用上限的存量行，又拦截任何企图写入或提级超出 `maxLevel` 的目标密级值；④ **行级 `CatalogRowFilterRule` 保护**：同步注入目标数据集有效行过滤谓词至写入 `WHERE` 条件，防止越权修改非授权部门/范围记录。

#### （3）受控元数据查询（`OpenMetadataResource.java` + `MetadataInternalResource.java`）
- **`GET /openapi/metadata/v1/assets`**：分页参数严格校验 `page >= 0` 且 `1 <= size <= 200`（`MAX_PAGE_SIZE = 200`，超限返回 400 `PARAM_INVALID`）；支持按 `keyword`、`domain`、`dept` 过滤。
- **`GET /openapi/metadata/v1/assets/{id}/columns`**：路径参数 `{id}` 执行 `UUID.fromString` 严格校验（非合法 UUID 直接拒绝 400 `PARAM_INVALID`）。
- **密级只降不升约束（`resolveEffectiveLevel`）**：允许调用方传入 `maxLevel` 将返回范围收窄至低于应用上限的密级；若请求 `maxLevel` 高于应用配置上限，直接拒绝 HTTP `403 LEVEL_NOT_ALLOWED`。

#### （4）受控数据字典查询（`OpenDictResource.java` + `ReferenceCodeInternalResource.java`）
- **`GET /openapi/dict/v1/codes?keyword=`**：返回已发布参考代码/数据字典清单（含编码、名称、版本与描述）。
- **`GET /openapi/dict/v1/codes/{code}/items?includeDisabled=false|true`**：默认仅返回有效启用码项；传入 `includeDisabled=true` 时可一并查询已停用历史码项以便上游历史数据对账。

---

## 2. 企业级上游系统、主数据与门户集成接口规范

### 2.1 企业应用内置连接器（`ConnectorRegistryService.java`，`PG-107`～`PG-109`）

平台已在 `ConnectorRegistryService` 中预置三类企业业务系统 HTTP/REST 集成连接器（支持凭证密文存储与敏感字段脱敏审计），并与通用 JDBC/离线文件通道互补：

| 连接器键（`connectorKey`） | 对应系统（PG） | 必填配置字段 | 支持认证方式（`authType`） | 支持同步策略（`syncMode`） | 落地引擎与数据口径 |
|---|---|---|---|---|---|
| **`erp_yonbip_opm`** | 用友 ERP / NCC（YonBIP OPM，`PG-107`） | `baseUrl`, `bizCenter`, `clientId`, `clientSecret`, `publicKey`, `path`, `targetTable` | `jwtLogin`（OPM 公钥签名换取令牌）、`oauth2ClientCredentials` | `FULL`、`INCREMENTAL_TIMESTAMP` | `YonbipOpmCredentialService` 加密托管凭证与 Token 刷新；`ApiRawLandingService` 分页拉取并以原生 `_dts_raw_record JSONB` + 业务主键 `_dts_business_key` `ON CONFLICT` Upsert 落入受管 ODS（`ods_finance_*`、`ods_proc_*`），支持 `ts` 时间戳与 `dr` 逻辑删除对账 |
| **`plm_http`** | PLM 研发管理系统（`PG-108`） | `baseUrl`, `method`, `path`, `targetTable` | `oauth2ClientCredentials`、`bearerToken`、`jwtLogin`、`apiKey`、`basic` | `FULL`、`INCREMENTAL_TIMESTAMP` | 面向物料、BOM、图文档与工程变更单的 HTTP/REST 增量与分页同步；同时支持达梦/Oracle/MySQL/SQL Server 只读 JDBC 视图直采兜底 |
| **`qmis_http`** | QMIS 质量管理系统（`PG-109`） | `baseUrl`, `method`, `path`, `targetTable` | `bearerToken`、`apiKey`、`oauth2ClientCredentials`、`jwtLogin`、`basic` | `FULL`、`INCREMENTAL_TIMESTAMP`、`APPEND` | 面向质检记录、不合格品（NCR）与质量指标的 HTTP/REST 同步；同时兼容只读 JDBC 视图或阶段性受控模板导入双通道 |

> **Kafka 与离线文件增强（`GAP-09/10/31/34`）**：`KafkaIngestionService`（`/api/ingestion/mq/{test|preview|pull|checkpoints/{taskId}}`）支持基于 `_dts_business_key` 的 Upsert 与完整 SSL/TLS 双向证书认证（`ssl.truststore.location`/`ssl.keystore.location`/`ssl.endpoint.identification.algorithm`）；`FileUploadResource`（`/api/ingestion/files/{upload|upload-and-parse|parse|land|log-templates}`）支持 `.xlsx`/`.xls`/`.csv`/`.json`/`.jsonl`/`.log`/`.txt` 直接解析与原生 `JSONB` 入湖。

### 2.2 一体化平台主数据同步与可选 F6 独立主数据模块（`PG-111` / `GAP-07`）

平台提供“默认内嵌 `dts-admin` 网关”与“可选独立 `dts-mdm` 权威服务（F6）”双模式平滑演进：

1. **`dts-admin` 既有主数据接收与导出链路（默认启用）**：
   - 上游推送/握手网关（`MdmGatewayResource.java`）：`POST /api/mdm/receive`（支持 JSON/Multipart/Text）、`POST /api/mdm/pull-requests`、`POST /api/mdm/handshake`；
   - 内部导出端点（`OpenMdmExportResource.java`）：`GET /api/internal/open-mdm/v1/depts`、`GET /api/internal/open-mdm/v1/users`（供 `dts-dataservice` 拉取刷新本地快照）；
   - 权威拉取/写回组件：`MdmChangePullSyncService`（同步更新本地组织树与 Keycloak `dept_code` 属性）、`MdmAuthorityWriteClient`（默认关闭，开启后受控回写主数据权威源）；
   - 参考手册：[DTS主数据接口接入指南.md](../intergration/mdm/DTS主数据接口接入指南.md)、[现场同步失败排障指南.md](../intergration/mdm/现场同步失败排障指南.md)。
2. **可选 F6 独立 `dts-mdm` 模块（`docker-compose.mdm.yml`，端口 `8089`，独占 `dts_mdm` 库）**：
   - **内部主数据维护接口（`MdmMaintenanceResource` `/api/internal/mdm/v1`）**：`GET/POST/PUT /orgs[/{deptCode}]`、`GET/POST/PUT /persons[/{personCode}|/department]`、`POST /mdm-sync`；
   - **内部导出与增量变更流（`OpenMdmExportResource` `/api/internal/open-mdm/v1`）**：`GET /depts`、`GET /users`、`GET /changes`（基于 `mdm_change_log` 与 PostgreSQL `xid8` 事务提交序，避免并发事务乱序漏拉）；
   - **影子迁移与对账接口（`MdmMigrationResource` `/api/internal/mdm/v1/migration`）**：`POST /import`、`POST /reconcile`、`POST /rollback`，配套运维脚本 `./bin/dts-mdm-migrate.sh import --dry-run | import | reconcile | rollback`；
   - **零停机 State-Pull 切换**：影子对账通过后，仅需在 `.env` 配置 `DTS_MDM_BASE_URL=http://dts-mdm:8089` 与 `DTS_MDM_TOKEN_DATASERVICE` 并重启 `dts-dataservice` 即可切换主数据拉取源；`dts-mdm` 停机不阻塞 `dts-dataservice` 本地快照服务。

### 2.3 门户单点登录（SSO）、PKI/USBKey、外部待办与需求反馈接口（`PG-136`～`PG-139`, `PG-066`）

| 集成场景 | 方法与路径 | 鉴权与安全机制 | 核心报文与行为契约 | 源码位置 |
|---|---|---|---|---|
| **多系统 SSO 协议底座** | Keycloak `/realms/S10/protocol/openid-connect/**` & `/protocol/saml` | OIDC 1.0 / OAuth 2.0 / SAML 2.0 | Token Claim 透传 `dept_code`、`roles`、`personnel_level`，支持统一登出（Backchannel/Frontchannel Logout） | `services/dts-keycloak/realm-dts.json` |
| **门户外部系统 SSO 快捷入口** | `GET/PUT/DELETE /api/infra/external-links[/{entryKey}]`、`POST /api/infra/external-links/{entryKey}/visit` | 已登录会话 / 管理员维护 | 登记受信任的 `http/https` 外部业务系统地址（OA/ERP/PLM 等），门户工作台 `workbench-sso-links-card` 展示并记录访问审计 | `InfraExternalLinkResource.java`、`WorkflowCenterPage.tsx` |
| **PKI/CA 与 USBKey 双因子认证** | `POST /api/security/pki/challenge`、`POST /api/security/pki/login`（`/pki-session` 链路） | 随机挑战码防重放 + PKCS#7 验签 | 提交 `originDataB64 + signDataB64 + certContentB64 + signType`，按 `signType`（普密 `RSA/PM` 或商密 `SM2`）路由厂商验签网关/SDK 校验后签发会话；详见 [pki-auth.md](../intergration/pki/pki-auth.md) 与 [pki-crypto-modes.md](../intergration/pki/pki-crypto-modes.md) | `PkiChallengeService.java`、`PkiVerificationService.java` |
| **外部系统任务待办集成** | `GET/PUT /api/internal/workbench/external-todos`；门户聚合 `GET /api/workbench/todos` | `ROLE_SERVICE_INTERNAL` / `ADMIN` / `OP_ADMIN` | `PUT` 幂等 Upsert 字段：`sourceSystem`, `externalTaskId`, `title`, `assigneeLogin`, `assigneeDept`, `status`, `externalUrl`, `dueAt`（ISO-8601）；`GET /api/workbench/todos` 服务端强制按当前用户与 `dept_code` 过滤防越权 | `WorkbenchExternalTodoResource.java`、`WorkbenchResource.java` |
| **用户需求收集与跟踪** | `GET/POST /api/workbench/requirements`、`PUT/DELETE /{id}`、`POST /{id}/status` | 登录用户可维护本人需求；状态受理限 `CATALOG_MAINTAINERS` / `OP_ADMIN` | 提报 `title`, `category`, `description`；支持本人/全局过滤与 `status` + `replyComment` 反馈闭环 | `WorkbenchRequirementResource.java` |
| **新增报表与站内通知** | `GET /api/notifications`、`GET /api/notifications/unread-count`、`POST /api/notifications/read` | 登录用户按授权受众范围只读拉取 | 按 `bi_report_link.published_at` / `publish_seq`（近 30 天）、质量告警（含 `alert_recovered_at` 消警）与运维告警聚合，支持单条或一键全部已读 | `PlatformNotificationResource.java`、`PlatformNotificationQueryService.java` |

---

## 3. 内部 State-Pull 服务间接口规范（`v2.2.5 @ b226dfb35`）

### 3.1 服务间统一鉴权头与访问控制
所有 `/api/internal/**` 端点仅限集群内部网络 `dts-core` 访问（不通过 Traefik 对外暴露），调用方须携带以下 HTTP 请求头并通过目标服务 `@PreAuthorize("hasAuthority('ROLE_SERVICE_INTERNAL') ...")` 校验：

| 请求头名称 | 必填 | 含义与示例 |
|---|---|---|
| `X-DTS-Service` | 是 | 调用方服务标识（如 `dts-dataservice`、`dts-analytics`、`dts-admin`、`dts-ingestion`），映射为安全主体 `service:<name>` |
| `X-DTS-Service-Token` | 是 | 对应服务的内部共享密钥令牌（由环境变量注入，与目标端白名单常量时间比对） |
| `X-DTS-App-Code` | 转发时必填 | `dts-dataservice` 转发外部调用时透传外部应用编码，用于下游权限审计 |
| `X-DTS-App-Max-Level` | 可选 | `dts-dataservice` 转发时透传外部应用最高密级（`PUBLIC`/`INTERNAL`/`SECRET`/`CONFIDENTIAL`），下游强制截断 |

### 3.2 统一数据访问策略 State-Pull 接口（`GAP-38`）

- **主路径（推荐，Fail-Closed）**：`POST /api/internal/v1/asset-permission/policy`（`AssetPermissionV1InternalResource.java`）
- **兼容路径**：`POST /api/internal/asset-permission/policy`（`AssetPermissionInternalResource.java`）
- **核心消费者**：`dts-analytics` `PlatformPermissionClient.sourceReadPolicy(...)`（**严格不缓存**，确保权限回收与行/列策略变更实时生效）。
- **请求体契约（`CheckRequest`）**：
  ```json
  {
    "username": "alice",
    "userRoles": ["ROLE_USER", "ROLE_DEPT_ANALYST"],
    "userDeptCode": "DEPT_PROC",
    "userClassification": "INTERNAL",
    "assetClassification": "INTERNAL",
    "action": "READ",
    "authorizationOnly": false,
    "asset": { "type": "DATASET", "id": "<dataset-uuid-or-key>", "key": "dws.dws_proc_plan" }
  }
  ```
- **响应体契约（`PolicyResponse`，HTTP 200）**：
  ```json
  {
    "applyRls": true,
    "predicates": ["data_level IN ('PUBLIC','INTERNAL')", "resp_dept_code = 'DEPT_PROC'"],
    "maskedColumns": ["supplier_phone", "contact_id_no"],
    "policySource": "RLS_AND_MASKING",
    "maskingStrategies": {
      "supplier_phone": "PHONE_MASK",
      "contact_id_no": "ID_CARD_MASK"
    },
    "bypassed": false
  }
  ```
- **Fail-Closed 错误语义（`/v1/asset-permission/policy`）**：
  - HTTP `403`：用户无访问权限（`applyRls=false`，`dts-analytics` 立即中断查询返回拒绝）；
  - HTTP `422`：目标数据集无法解析（`dataset_not_resolved`，严禁放行未受管原始表）；
  - 响应缺失必要字段或 `applyRls=false && bypassed=false` 或网络超时：调用方按 `UNAVAILABLE` 安全拒绝。

### 3.3 其他内部 State-Pull 端点清册

| 所属服务 | 内部端点路径 | 鉴权主体约束 | 用途说明 |
|---|---|---|---|
| `dts-platform` | `GET /api/internal/data-api/v1/catalog`<br>`POST /api/internal/data-api/v1/{code}/{query\|batch\|write}` | `ROLE_SERVICE_INTERNAL` 且 `service:dts-dataservice` | 供 `dts-dataservice` 同步已发布数据 API 清单并转发查询/批量/受控写入 |
| `dts-platform` | `GET /api/internal/metadata/v1/assets`<br>`GET /api/internal/metadata/v1/assets/{id}/columns` | `ROLE_SERVICE_INTERNAL` | 供 `dts-dataservice` 只读拉取已发布资产与字段元数据（受 `maxLevel` 约束） |
| `dts-platform` | `GET /api/internal/dict/v1/codes`<br>`GET /api/internal/dict/v1/codes/{code}/items` | `ROLE_SERVICE_INTERNAL` | 供 `dts-dataservice` 只读拉取数据字典与参考代码项 |
| `dts-platform` | `POST /api/internal/indicators/plan` | `ROLE_SERVICE_INTERNAL` | 供 `dts-analytics` 语义分析拉取指标计算计划 |
| `dts-platform` | `POST /api/internal/security/backups/plans/{planId}/runs` | `ROLE_SERVICE_INTERNAL` | 供定时备份调度/脚本回写 `security_backup_run` 执行制品、校验和与成败状态 |
| `dts-platform` | `POST /api/internal/modeling/ingestion-targets/structure-policy` | `ROLE_SERVICE_INTERNAL` | 供 `dts-ingestion` 在写入受管模型目标 ODS 表前校验目标列结构策略 |
| `dts-platform` / `dts-analytics` / `dts-ingestion` | `GET /api/internal/dept-unification/audit-summary` | `ROLE_SERVICE_INTERNAL` | 供 F5 部门编码统一工具（`bin/dts-dept-code-unify.sh audit-all`）跨服务只读核对旧 ID 残余量 |
| `dts-admin` / `dts-mdm` | `GET /api/internal/open-mdm/v1/{depts\|users\|changes}` | `ROLE_SERVICE_INTERNAL` | 供 `dts-dataservice` 与 `dts-admin` 状态拉取权威组织、人员与增量变更流 |

---

## 4. 外部业务系统真机联调台账（`V225-F1/S12/T02`）

| 联调编号 | 对应 PG | 目标外部系统 | 平台侧底座就绪状态（`v2.2.5 @ b226dfb35`） | 联调前甲方必须提供的外部前置条件 | 现场实机联调验收证据（待采集） | 当前联调状态 |
|---|---|---|---|---|---|---|
| `INT-01` | `PG-107` | 用友 ERP（YonBIP OPM） | `erp_yonbip_opm` 连接器、凭证托管、Token 刷新、`ApiRawLandingService` Upsert 与预算/采购 ODS 模板已就绪 | 真实测试账套 URL、AppKey/AppSecret/公钥、接口白名单、主键/`ts`/`dr` 字段确认单 | 真实账套拉取日志、ODS 行数与预算/采购金额逐笔对账签字单 | **待甲方提供真实账套联调** |
| `INT-02` | `PG-108` | PLM 系统 | `plm_http` 标准连接器 + 通用 JDBC（达梦/Oracle/MySQL/SQL Server）多驱动挂载已就绪 | PLM 只读库账号或 REST 接口文档、网络策略放通、字段字典 | 连接测试截图、采集入 ODS 行数及核心项目/型号字段对账单 | **待甲方提供 PLM 环境联调** |
| `INT-03` | `PG-109` | QMIS 质量系统 | `qmis_http` 标准连接器 + 质量 dbt 模型 + Excel/JDBC 双通道已就绪 | QMIS 直连接口/只读视图权限，或书面确认阶段性采用受控模板导入（走 `PG-142`） | QMIS 直连采集记录与对账单，或双方签署的阶段口径确认单 | **待甲方明确接口或签署口径** |
| `INT-04` | `PG-110` | 线下业务数据（Excel/CSV/JSON/Log/填报） | JSON/Log 直落 ODS、原生 `JSONB` 推断与自定义填报（快照隔离 + Excel/CSV 导入）已就绪 | 现场脱敏/真实业务样本文件（覆盖财务、质量、采购、设备、专利） | 四类格式上传解析截图、错误行定位演示、入 ODS 对账单 | **阶段 1 就绪，待现场样本验收** |
| `INT-05` | `PG-111` | 一体化平台（人员/组织） | `dts-admin` MDM 网关 + 可选 F6 `dts-mdm`（`builds/dts-mdm` + `docker-compose.mdm.yml` + `bin/dts-mdm-migrate.sh`）已就绪 | 一体化平台推送测试环境或拉取接口凭证、组织树编码映射表及 F6 启用确认 | 增量/全量同步日志、部门树与人员 `dept_code` 一致性对账单 | **待甲方提供一体化平台联调** |
| `INT-06` | `PG-112` | 第三方应用数据交换 | `dts-dataservice` 四类开放接口（MDM/数据/元数据/字典）、三格式与行级受控写入已就绪 | 选定至少 1 家真实第三方消费系统、分配 IP 白名单与 `maxLevel` 上限 | 真实调用成功/越权拒绝/行级防篡改/超频限流审计截图与消费方签字 | **待甲方指定第三方应用联调** |
| `INT-07` | `PG-136`, `PG-137` | 多系统 SSO 与外部待办 | Keycloak `S10` OIDC/SAML、`InfraExternalLinkResource` 与 `WorkbenchExternalTodoResource` 已就绪 | 甲方参与集成的目标业务系统清单、回调地址、账号映射与待办推送契约 | 跨系统免重复登录、外部待办可见跳转及统一登出录屏与测试报告 | **待甲方提供对接系统联调** |
| `INT-08` | `PG-066` | PKI/CA 与 USBKey | `/api/security/pki/*`（`/pki-session`）普密/商密挑战-验签-会话链路已实现 | 甲方真机 USBKey、CA 根/中间证书、厂商验签网关或 SDK JAR | 正常插 Key 登录、拔 Key、过期/吊销证书拒绝及退出审计留证 | **待甲方提供真机 USBKey 联调** |

---

## 5. 离线契约自检步骤（现场联调前必跑）

在尚未接入甲方真实外部系统前，研发与实施团队可通过以下离线单元与契约测试提前锁定平台侧接口零回归：

```bash
# 1. dts-dataservice 开放接口、鉴权、CSV/XML 序列化、元数据/字典与受控写入契约测试
mvn -f source/dts-dataservice/pom.xml test \
  -Dtest=OpenApiAccessFilterTest,OpenDataResourceTest,OpenMetadataAndDictResourceTest,SimpleCsvXmlTest,OpenMdmConsumerContractTest

# 2. dts-admin MDM 接收网关与导出契约测试
mvn -f source/dts-admin/pom.xml test \
  -Dtest=MdmGatewayServicePartialValidationTest,OpenMdmExportServiceTest,OpenMdmExportResourceTest

# 3. dts-platform 用友 OPM、企业连接器注册与统一权限策略契约测试
mvn -f source/dts-platform/pom.xml test \
  -Dtest=YonbipOpmCredentialServiceTest,YonbipOpmCredentialResourceTest,ConnectorRegistryServiceTest

# 4. dts-ingestion API/Kafka 业务主键 Upsert 与 SSL 认证契约测试
mvn -f source/dts-ingestion/pom.xml test \
  -Dtest=ApiBusinessKeyUpsertTest,KafkaIngestionServiceUnitTest,ConnectorCapabilityServiceTest
```
