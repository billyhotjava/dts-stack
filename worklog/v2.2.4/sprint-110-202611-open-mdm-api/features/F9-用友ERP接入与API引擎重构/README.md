# F9：用友 ERP 接入与 API 采集引擎去硬编码重构（Feature）

**稳定标识**：`DTS-ERP-YONBIP-INGESTION`
**归属**：[Sprint-110](../../README.md) · 版本：`v2.2.4` · 建立日期：2026-11-25
**优先级**：P0
**状态**：DRAFT（已按评审收敛首期，真实协议及联调条件待确认）
**依据资料**：
- 用友交付源码与样例：`worklog/v2.2.4/s10/req/erp/demo/src/`（`OpenAPITest.java`、`OpenAPIUtil-1.0.0.jar`、`example.json`）
- 历史接口与指标文档：`worklog/v2.2.4/s10/req/erp/ERP-BI系统接口V2.0.docx`、`DTS-用友ERP-API对接说明-v1.0.docx`、`DTS调用用友ERP数据接口规范-草案.md`、`ERP项目预算执行指标设计-讨论稿-v0.3.docx`
- 既有工作：[Sprint 109/F2/S7/T03 通用 REST 验证](../../../sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/stories/S7-API分页落库与取消安全/T03-验证通用REST采集与恢复边界.md)、[Sprint 109/F2/S9/T02 ERP 真实联调与对账](../../../sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/stories/S9-平台接入验收与业务系统联调/T02-完成ERP实际接入联调与对账.md)（PG-107 / S10DC-353）、[Sprint 109/F2/S14 目标表规则](../../../sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/stories/S14-三类接入目标表规则统一与去阻断重构/README.md)

---

## 1. 背景与目标

仓库中的用友 YonBIP/NCC 样件展示了 OPM 原生调用方式，其中 Java 样例只有默认授权模式和 L0。样件提供以下协议线索，实际环境仍以双方确认的脱敏请求、响应和接口约定为准。

1. 向令牌端点取令牌。样件使用 RSA 公钥加密与签名。
2. 向业务查询端点提交签名 POST。样件路径为 `/nccloud/api/pim/bi/queryData`，请求体为 `{}`，明细位于 `$.data.datas`。V0.4 的固定令牌、三个独立地址与 `data.items` 是待协商的接口草案，双方须明确首期采用的协议和对象。

**首期目标**：从获准的 DTS 执行环境验证一个用友只读明细接口。使用托管连接完成鉴权、资源预览、手动及周期采集，在能验证组织范围和批次完整性的条件下发布 ODS 快照，保留失败前最近一次成功快照。业务指标、金额和状态的验收沿用 PG-107 的业务对账条件。

**累计范围**：H01～H09 保留为平台改造账本。优先实现上述路径实际需要的受控访问、OPM 策略接入、POST JSON 与响应校验、目标表写入及页面配置。Body 分页、增量与历史补采、多格式时间游标、password 与 L1～L4、其他鉴权迁移及通用表单扩展，按用友确认的接口、现有调用方兼容回归和本期容量确认后安排。PBS、预算档案、STG 与大屏指标以真实数据交付和业务确认作后续输入。

---

## 2. 去硬编码原则与架构决策（ADR）

> 用友资源路径、账套、请求及响应映射由托管连接和资源契约配置。访问权限、网络准入、TLS、凭据生命周期及删除权限由后端统一执行。

| 编号 | 决策点 | 选择 | 理由与避免写死的措施 |
|---|---|---|---|
| **ADR-F9-01** | SDK 使用方式 | 生产依赖使用 JDK 21、HttpClient5、Jackson。SDK 仅用于本地协议比对。 | 确定性的签名逐字比对，RSA 以独立实现解密互通和用友端验证为准。 |
| **ADR-F9-02** | 鉴权扩展架构 | 复用 `ApiAuthProviderRegistry` 及现有鉴权方式，通过 `ApiAuthStrategy` 接入首个 OPM 策略。受限传输由引擎提供。 | 前端渲染、`dts-platform` 凭据持久化和 `dts-ingestion` 运行态采用同一字段定义。现有连接和方式保留原有行为。 |
| **ADR-F9-03** | 私网访问 | 默认维持现有拒绝策略。确需直连时按 S1/T01 由运维审批，授权限定托管连接、环境、精确目的地址及端口，全程验证 TLS。 | 网络准入由服务端执行，业务、令牌、探测统一校验。 |
| **ADR-F9-04** | 业务错误与令牌失效 | 从确认的报文配置成功路径和状态码。HTTP 401 先分类，再按具体策略恢复。 | 命中确认的失效条件且允许重试时最多重取一次。用户侧使用脱敏的错误摘要。 |
| **ADR-F9-05** | OPM 参数 | 根据现场确认配置令牌路径、账套、授权方式、安全等级和响应映射。 | 首期只承诺已验证的组合。样件的默认授权和 L0 可作为验证起点。 |
| **ADR-F9-06** | 探活与预览 | 探活使用当前凭据重新认证。资源预览只对后端登记的只读资源执行，统一使用受限传输和输出限额。 | 获取凭据前检查实际调用者的连接使用权，后端按授权范围过滤和脱敏样本。 |
| **ADR-F9-07** | 全量快照 | 现有 `append_dedup` 保持默认。仅对已确认完整并可判明归属的全量批次使用 `replace_snapshot`。 | 复用任务归属、同表写入互斥和批次回执，仅在事务中替换本任务对应资源的数据，失败保留最近成功快照。 |
| **ADR-F9-08** | 凭据安全 | 通过托管 `secrets` / `secretRefs` 保存与轮换。令牌缓存按连接和认证版本隔离。 | 前置核查已提交的疑似凭据及个人信息，由用友判断有效性并处置轮换，联调和测试使用脱敏材料。 |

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
  │  选择已注册的 yonbipOpm，按字段契约保存托管凭据
  │  运维批准特定环境和连接的 HTTPS 目的，限定只读资源
  ▼
API 接入向导（ApiAccessStep）
  │  选择托管连接，配置：method=POST、path=/nccloud/api/pim/bi/queryData、bodyTemplate={}、
  │  按确认的响应契约配置映射和完整性校验，通过授权后预览已登记的资源
  ▼
采集执行引擎（ApiHttpEngine + ApiAuthStrategy[yonbipOpm]）
  │  1) 用受限传输完成令牌交换，按连接和认证版本缓存
  │  2) 发送已确认的只读查询，检查认证、业务成功和记录结构
  │  3) 完成全部已约定页面，验证范围、总量或约定的完成信号
  ▼
原始层落库（ApiRawLandingService）
  │  完整批次按任务与资源范围原子发布，故障保留最近成功批次
  ▼
ODS 传输验收（记录内容及重复次数对账，字段缺口交给后续业务核对）
```

---

## 5. Story 列表

| Story | 目标与可验证产出 | Task 数 | 依赖 | 状态 |
|---|---|---|---|---|
| [S1：DTS API 采集引擎去硬编码重构](stories/S1-DTS-API采集引擎去硬编码重构/README.md) | 受控连接和探测、鉴权策略、POST JSON 与业务校验、现有 ODS 规则下的完整快照替换 | 4 | S4/T02 前置确认及 Sprint 109/F2/S14 | DRAFT |
| [S2：用友 YonBIP OPM 协议插件与配置化适配](stories/S2-用友YonBIP-OPM协议插件与配置化适配/README.md) | 用确认的授权与安全等级验证签名、令牌及业务请求。独立向量验收与样件凭据核查可先行 | 3 | S4/T02 协议确认，S1/T02、S1/T03 接口 | DRAFT |
| [S3：API 连接管理与接入向导契约驱动化改造](stories/S3-API连接管理与接入向导契约驱动化改造/README.md) | 在既有页面完成单接口连接保存、密钥轮换、受控探活与 POST 资源小样本预览 | 2 | S1/S2 首期契约，衔接 Sprint 109/F2/S14 | DRAFT |
| [S4：用友 ERP 明细接口配置接入与端到端验收](stories/S4-用友ERP明细接口配置接入与端到端验收/README.md) | 先确认一条真实路径，再分别验证本机 Mock、真实测试账套、正式页面和业务对账条件 | 2 | 前置可先行，交付验证依赖 S1～S3 首期与 Sprint 109/F2/S7/T03 | DRAFT |

统计：**4 Story、11 Task**（均为 DRAFT）。

---

## 6. 实施顺序与工程约束

1. **GitNexus 影响分析先行**：实施 S1～S3 修改任何已有类/方法前，必须先执行 `impact` 分析并记录调用链风险；提交前执行 `detect_changes`。
2. **先验证真实依赖，再确定实施范围**。先做 S4/T02 的协议与网络前置验证及 S2/T03 凭据核查。用友、甲方信息化及 DTS 联调负责人和可用窗口待安排。正式输入包括批准的测试连接、HTTPS 信任材料、只读资源、脱敏成功和错误报文、组织和时间范围、分页及总量解释。前置未满足时，可先完成脱敏向量和测试设计，真实协议相关开发、场景验收及对外承诺待确认。
3. **按一个对象完成首条采集路径**。S1/S2 确认接口和测试条件后，S3 接入既有页面，S4 联合验证。真实 ERP REST 路径复用 Sprint 109/F2/S7/T03 的恢复验证，之前因出站准入未跑通的环境验证须补做。
4. **验证边界遵循 `AGENTS.md`**。本机完成源码、单元和组件验证。在鲲鹏按 `imgversion.conf` 正式构建交付包并做运行态整栈验证。部署须经用户确认，正式包、部署、真实页面与业务验收分别登记。F9 证据与 PG-107 互相引用，业务方确认前不关闭 PG-107。

---

## 7. 数据交付与指标边界

样件 `example.json` 有 115 条、每条 39 字段，仅用于固定样本的传输和解析验证。真实接口能否完整返回约定范围由 S4/T02 验证。以下缺口纳入 S4 数据核查，业务指标按 v0.3 单独确认。

- 缺各环节稳定行标识、`ts`、`dr`、有效状态和冲销信息。宽表可能重复展开金额，需要按请购、订单、入库等各自粒度确认规则。缺实际请购和订单日期会影响截至日统计。
- `ct_code`、`req_dept` 缺值，样件没有 PBS 编码和四类计划日期。PBS/项目预算档案还缺真实地址、样例与层级映射。历史回算依赖源端历史或留存版本。
- 15 项是条件可算的指标清单。9 项仍需基础数据完备，另 6 项还需行级对应和分配量。订单入库率分子仅纳入关联有效订单的净入库额，入库金额卡按其自身全量范围核对。

**首期完成依据**：通过该对象的授权、传输、完整快照发布及失败保留验收，四个交付阶段分别留证。后续平台能力、档案和指标保留待办，按实测范围记录。
