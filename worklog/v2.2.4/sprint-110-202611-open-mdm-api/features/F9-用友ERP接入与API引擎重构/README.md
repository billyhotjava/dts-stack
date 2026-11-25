# F9：用友 ERP 接入与 API 采集引擎去硬编码重构（Feature）

**稳定标识**：`DTS-ERP-YONBIP-INGESTION`
**归属**：[Sprint-110](../../README.md) · 版本：`v2.2.4` · 建立日期：2026-11-25
**优先级**：P0
**状态**：DRAFT（方案已写入，待评审确认后启动开发）
**依据资料**：
- 用友交付源码与样例：`worklog/v2.2.4/s10/req/erp/demo/src/`（`OpenAPITest.java`、`OpenAPIUtil-1.0.0.jar`、`example.json`）
- 历史接口与指标文档：`worklog/v2.2.4/s10/req/erp/ERP-BI系统接口V2.0.docx`、`DTS-用友ERP-API对接说明-v1.0.docx`、`DTS调用用友ERP数据接口规范-草案.md`、`ERP项目预算执行指标设计-讨论稿-v0.3.docx`

---

## 1. 背景与目标

用友 ERP（YonBIP/NCC）当前以开放平台 OPM 原生协议交付业务查询接口（见 `demo/src/OpenAPITest.java`、`OpenAPIUtil-1.0.0.jar` 与 `example.json`），核心调用链路为：

1. 向令牌端点（如 `POST /nccloud/opm/accesstoken`）以 RSA 公钥加密 `client_secret` 并附加 `SHA1PRNG`+`SHA-256` 签名换取 `access_token`（及对称密钥 `security_key`）；
2. 向业务查询端点（如 `POST /nccloud/api/pim/bi/queryData`，Body 为 `{}`）携带 `access_token`、`client_id`、`signature` 等请求头调用并按安全等级（`L0`～`L4`）处理报文，提取 `$.data.datas` 落地至 DTS ODS 表。

本 Feature 有两个并重目标：

1. **彻底重构 DTS 现有 API 采集链路中的硬编码（写死）问题**：解除内网地址硬拦截、鉴权三处重复写死、连通测试写死 `GET` 与超时上限、HTTP 200 假成功无校验、`bodyTemplate` 序列化缺陷、仅支持 Query 分页/游标、以及落库仅支持追加去重等问题，把所有策略沉淀为**通用、契约驱动、界面与配置可控**的平台能力。
2. **以插件化、零硬编码的方式完成用友 ERP 接入**：基于重构后的通用 API 采集底座实现可配置的 YonBIP/NCC OPM 鉴权插件，在 DTS 界面完成托管连接创建、API 资源配置、小样本预览与全量采集落库，完整拉取 `example.json` 对应的数据；后续用友新增 PBS 档案、项目预算档案或其他同协议接口时，**无需改代码，直接通过配置新增资源即可接入**。

---

## 2. 去硬编码原则与架构决策（ADR）

> **核心红线**：无论是 DTS 存量代码还是本次新增的用友 OPM 适配，**严禁写死**任何业务接口路径、账套编码、密钥/公钥、请求方法、请求体、响应记录路径、业务成功码、固定附加请求头或单一落库策略。所有差异项必须通过**后端策略配置、鉴权契约元数据或前端表单**驱动。

| 编号 | 决策点 | 选择 | 理由与避免写死的措施 |
|---|---|---|---|
| **ADR-F9-01** | 是否直接引入 `OpenAPIUtil-1.0.0.jar` | **禁止在生产依赖中引入该 JAR**；基于 JDK 21 + HttpClient5 + Jackson 纯净实现 `YonbipOpmAuthStrategy` | 官方 JAR 强依赖 FastJSON 1.x 与 commons-codec、未设 `readTimeout` 易挂死线程、硬编码 `http://`、`gzip` 响应头当 Charset 解析会抛异常、多处依赖 OS 默认编码。官方 JAR **仅作为测试向量对拍工具**验证字节级一致性。 |
| **ADR-F9-02** | 鉴权扩展架构 | 抽象统一 `ApiAuthStrategy` SPI，`ApiAuthProviderRegistry` 作为前后端唯一真源 | 消除 `ApiHttpEngine` 超长 `if/else`、`ConnectorCapabilityService` 重复清单、前端 `API_AUTH_CATALOG` 写死列表三处脱节问题。新增鉴权方式只需注册一个 Strategy Bean，前端按 `/api/ingestion/api/auth-providers` 动态渲染。 |
| **ADR-F9-03** | 内网与明文 HTTP 访问控制 | 在 `ApiProperties` 增加运维级 `allowedPrivateHosts` / `allowedPrivateCidrs` 受控白名单（默认空），保留全局 SSRF 防护与高危网段拦截 | 替换 `ApiHttpEngine` 中写死的 `allowNonGlobalTargetsForTests = false`。仅当目标主机命中管理员显式配置的私网白名单时放行私网单播地址，仍强制拒绝链路本地/云元数据（`169.254.0.0/16`）、未指定地址（`0.0.0.0`）和组播地址。 |
| **ADR-F9-04** | 业务错误判断与 Token 失效恢复 | 引入通用的、完全可配置的 `responsePolicy`（`successPath`/`successValues`/`codePath`/`successCodes`/`messagePath`/`tokenInvalidCodes`） | 绝不把 `"success"` 或 `"1000000000"` 写死进引擎。任何返回 HTTP 200 但业务体失败的第三方系统均可通过配置拦截报错；命中 `tokenInvalidCodes` 或 HTTP 401 时统一委托 `ApiAuthStrategy` 清缓存并重试一次。 |
| **ADR-F9-05** | OPM 协议参数配置化 | Token 路径、账套编码、授权模式（`client_credentials`/`password`）、安全等级（`L0`～`L4`）、附加协议头、Token 字段路径均作为 `yonbipOpm` 可配置项（带合理默认值，均可覆盖） | 避免将 `/nccloud/opm/accesstoken`、`repeat_check=Y`、`ucg_flag=y`、`L0`、`data.access_token` 等写死在代码逻辑中；适配不同 YonBIP/NCC 版本或客户网关定制时无需发版。 |
| **ADR-F9-06** | 连通测试与 POST 查询探测 | 连通测试超时与最大响应字节移入 `ApiProperties.TestProbe`；允许配置只读 `GET`/`POST` 及 `bodyTemplate`/`responsePolicy`；连接级测试优先调用 `ApiAuthStrategy.probeConnection` | 解决现有 `ApiConnectorContractResource` 和前端写死 `method="GET"`、写死 `5s/1MB`、以及连接测试写死访问 `/` 导致 ERP 必报 404 的问题。 |
| **ADR-F9-07** | 全量快照落库策略 | 在 `landing` 契约中新增可配置 `writeMode`：`append_dedup`（默认，保持兼容）与 `replace_snapshot`（同事务按 `_dts_source_resource` 全量替换最新快照） | 解决 `ApiRawLandingService` 写死 `ON CONFLICT DO NOTHING` 导致无主键、无 `ts` 的全量快照接口在二次同步后新旧记录并存的问题；且全量替换在同一事务内执行，失败自动回滚不丢旧快照。 |
| **ADR-F9-08** | 凭据安全管理 | 所有密钥（`clientSecret`、密码、可选私钥）统一走平台托管 `secrets` / `secretRefs` 加密保存，不落明文、不回显；清理仓库中 `OpenAPITest.java` 里的疑似真实凭据 | 严格遵守平台 D6 密钥不落明文规则与安全基线。 |

---

## 3. DTS 存量 API 写死问题审计账本（重构基线）

勘察时间：2026-11-25（基于当前 `v2.2.4` 工作区源码）：

| 编号 | 存量写死问题 | 源码证据（文件:行号） | 归属重构 Task |
|---|---|---|---|
| **H01** | 生产构造函数写死 `allowNonGlobalTargetsForTests = false`，所有私网 IP 均被硬拦截，`allowedHosts` 亦无法放行 | `dts-ingestion/.../api/ApiHttpEngine.java:173-187,1489-1495` | S1/T01 |
| **H02** | 鉴权方式在 `ApiHttpEngine`（`SUPPORTED_AUTH_PROVIDERS` + `if/else`）、`ApiAuthProviderRegistry`、`ConnectorCapabilityService`、前端 `helpers.tsx`（`API_AUTH_CATALOG`）**四处重复写死**；前端 `ConnectionProfileFormModal` 硬编码 `jwtLogin` 组装逻辑 | `ApiHttpEngine.java:65-72,966-1012`<br>`ConnectorCapabilityService.java:263-274`<br>`helpers.tsx:218-357`<br>`ConnectionProfileFormModal.tsx:464-476` | S1/T02、S3/T01 |
| **H03** | Token 缓存默认有效期（`30m`）与刷新提前量（`60s`）写死为常量；401 清缓存重试写死仅对 `jwtLogin` 生效 | `ApiHttpEngine.java:62-63,389-397,1042,1081` | S1/T02 |
| **H04** | 仅按 HTTP 2xx 判定成功，无法配置业务响应成功条件，HTTP 200 业务失败会被误判为空数据 | `ApiHttpEngine.java:374-388` | S1/T03 |
| **H05** | 连通测试写死 `5_000ms` 超时、`1_048_576` 字节上限、仅允许 `method="GET"`；`CONNECTION_TEST_RESOURCE_KEYS` 遗漏 `bodyTemplate`/`headers`/`responsePolicy`；连接级测试写死请求 `GET /` | `ApiConnectorContractResource.java:37-42,186,213-215,265-272`<br>`accessPlanPayload.ts:183`<br>`ConnectionProfileFormModal.tsx:559` | S1/T01、S3/T01、S3/T02 |
| **H06** | `bodyTemplate` 被前端解析成 JSON 对象后，后端直接 `String.valueOf(bodyTemplate)` 导致序列化成非法 JSON（`{k=v}`）；默认 `Content-Type` 写死为 `application/octet-stream`；分页与游标写死只能注入 URL Query，不支持注入 JSON Body | `ApiHttpEngine.java:441-488,549-563,864-885`<br>`ingestionFormHelpers.ts:945` | S1/T03 |
| **H07** | 前端 `ApiAccessStep.tsx` 缺少请求体模板、响应校验、落库模式入口；`apiRecordPath` 提示“根数组留空”与后端 `recordPath` 为空即返回空列表的写死逻辑冲突 | `ApiAccessStep.tsx:134-174`<br>`ApiHttpEngine.java:567-573` | S1/T03、S3/T02 |
| **H08** | 原始层落库写死 `ON CONFLICT (_dts_source_resource, _dts_record_hash) DO NOTHING`，无主键全量快照接口二次同步会出现新旧数据混杂 | `ApiRawLandingService.java:272-280,458-465` | S1/T04 |
| **H09** | `CursorTracker` 时间解析写死仅支持 epoch 与 ISO-8601 `Instant.parse()`，无法解析 `yyyy-MM-dd HH:mm:ss` 等国内 ERP 常见时间格式且时区不可配 | `CursorTracker.java:87-103` | S1/T04 |

---

## 4. 端到端契约链（Vertical Slice）

```
连接管理（ConnectionProfileFormModal）
  │  从 /api/ingestion/api/auth-providers 动态加载鉴权表单，选择 yonbipOpm
  │  配置：baseUrl、allowHttp、tokenPath、bizCenter、clientId、clientSecret(secretRef)、publicKey、secretLevel、extraHeaders
  ▼
API 接入向导（ApiAccessStep）
  │  选择托管连接，配置：method=POST、path=/nccloud/api/pim/bi/queryData、bodyTemplate={}、
  │  recordPath=data.datas、responsePolicy(successPath/codePath/messagePath)、landing.writeMode=replace_snapshot
  │  点击“测试并预览小样本” ──► POST /api/ingestion/api/test-connection（支持只读 POST + bodyTemplate）
  ▼
采集执行引擎（ApiHttpEngine + ApiAuthStrategy[yonbipOpm]）
  │  1) 校验 URL 与受控私网白名单（ApiProperties.allowedPrivateHosts/Cidrs）
  │  2) Strategy 获取并缓存 Token（RSA-OAEP-SHA256 + SHA1PRNG-SHA256 签名）
  │  3) 渲染 JSON Body（含可选 body 分页/游标）→ 计算 signature → 按 secretLevel 加密/压缩 → 发送 POST
  │  4) 按 secretLevel 解密/解压 → responsePolicy 校验业务成功（Token 失效则刷新重试一次）→ JsonPathLite 提取 records
  ▼
原始层落库（ApiRawLandingService）
  │  按 landing.writeMode（append_dedup / replace_snapshot）写入 ods_api_<source>_<resource>（PG JSONB）
  ▼
模型工作台 / 下游建模（STG 视图提取 39 个业务字段，供大屏与指标对账使用）
```

---

## 5. Story 列表

| Story | 目标与可验证产出 | Task 数 | 依赖 | 状态 |
|---|---|---|---|---|
| [S1：DTS API 采集引擎去硬编码重构](stories/S1-DTS-API采集引擎去硬编码重构/README.md) | 消除 H01～H09 后端硬编码：受控私网白名单、可插拔 `ApiAuthStrategy` SPI 与唯一契约真源、通用 `responsePolicy`、Body 序列化修复及 Body 分页/游标、自定义时间格式游标、`replace_snapshot` 落库模式 | 4 | 无 | DRAFT |
| [S2：用友 YonBIP OPM 协议插件与配置化适配](stories/S2-用友YonBIP-OPM协议插件与配置化适配/README.md) | 基于 `ApiAuthStrategy` SPI 纯净实现完全配置化的 `yonbipOpm` 插件（RSA/SHA1PRNG-SHA256/AES-CTR/GZIP/Token 缓存与刷新），通过官方 JAR 字节级向量对拍；完成仓库样例凭据脱敏 | 3 | S1/T02、S1/T03 | DRAFT |
| [S3：API 连接管理与接入向导契约驱动化改造](stories/S3-API连接管理与接入向导契约驱动化改造/README.md) | 前端鉴权表单彻底改为由后端契约驱动；支持连接级探活、API 资源 `POST` 请求体模板、通用响应校验配置、落库模式选择及 `POST` 小样本在线预览 | 2 | S1/T01～T04、S2/T02 | DRAFT |
| [S4：用友 ERP 明细接口配置接入与端到端验收](stories/S4-用友ERP明细接口配置接入与端到端验收/README.md) | 搭建协议级 Mock OPM 服务还原 `example.json` 场景跑通全链路集成测试；对接用友真实测试/现场环境完成四阶段验收，并归档数据质量与字段缺口核对记录 | 2 | S1～S3 | DRAFT |

统计：**4 Story、11 Task**（均为 DRAFT）。

---

## 6. 实施顺序与工程约束

1. **GitNexus 影响分析先行**：实施 S1～S3 修改任何已有类/方法前，必须先执行 `impact` 分析并记录调用链风险；提交前执行 `detect_changes`。
2. **并行与依赖**：
   - S1/T01（网络与探测配置）与 S1/T04（落库快照与时间游标）可与 S1/T02（鉴权 SPI）并行；
   - S2 依赖 S1/T02 提供的 `ApiAuthStrategy` SPI 与 S1/T03 的 `responsePolicy` 契约；
   - S3 依赖 S1/S2 后端契约与测试接口定型；
   - S4 在 S1～S3 本机测试全绿后启动 Mock 全链路与真实环境四阶段验收。
3. **验证边界（遵循 `AGENTS.md`）**：源码/单测/集成测试/前端构建与组件契约测试全部在本机完成；正式镜像严格遵循 `imgversion.conf` 在远程鲲鹏（`116.204.84.99`）构建；部署与现场操作前须经用户确认；分别报告“源码/测试、正式构建/交付包、容器部署、真实页面验收”四阶段结果。

---

## 7. 已知外部数据风险（非 DTS 阻断但需与用友并行跟进）

本 Feature 可保证 DTS 稳定拉取并完整落库 `nccloud/api/pim/bi/queryData` 返回的全部记录。但依据对 `example.json`（115 条、39 字段）的剖析，以下用友侧数据问题会影响下游指标准确性，须在 S4 联调中同步书面反馈用友：

- 无任何单据/行主键、`ts`（修改时间）、`dr`（删除标记）及单据状态（这也是 S1/T04 增加 `replace_snapshot` 的直接动因）；
- 宽表 1:N 展开导致 `budget_mny`/`pray_mny`/`po_mny`/`in_mny`/`ct_mny` 重复膨胀，且存在空下游行（如 `QG2026111600000249`）；
- `ct_code`、`req_dept` 全空；5 行未出库但有 `out_price`；缺 PBS 编码及全部 4 个计划日期；
- PBS 档案与项目预算档案接口尚未交付地址与样例（交付后可直接复用本 Feature 能力通过配置接入）。
