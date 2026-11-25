# F9/S1：DTS API 采集引擎去硬编码重构

归属：[F9 用友 ERP 接入与 API 采集引擎去硬编码重构](../../README.md) · 状态：**DRAFT** · 优先级：P0

---

## 1. 使用场景与重构范围

彻底清理 DTS 现有 `dts-ingestion` API 采集链路中的 9 类硬编码（见 Feature 账本 H01～H09），将原先写死在代码中的网络拦截、鉴权分支、连通测试参数、成功判定、请求体序列化、Query 分页/游标、时间格式与落库策略重构为**通用、可配置、可插拔的平台能力**，既消除存量技术债，也为用友 ERP 及后续其他第三方系统接入提供零硬编码底座。

- 消除 `ApiHttpEngine` 写死禁私网与连通测试写死 `GET`/`5s`/`1MB`（T01）；
- 抽出 `ApiAuthStrategy` SPI，令 `ApiAuthProviderRegistry` 成为 `ApiHttpEngine`、`ConnectorCapabilityService` 与前端的唯一真源，消除 4 处重复维护与写死 Token TTL/401 分支（T02）；
- 引入通用可配置 `responsePolicy`，修复 `bodyTemplate` Map 序列化 Bug，支持分页与游标注入 JSON Body，统一 `recordPath` 空值语义（T03）；
- 引入 `landing.writeMode`（支持 `append_dedup` 与同事务 `replace_snapshot`）与可配置时间格式/时区的 `CursorTracker`（T04）。

---

## 2. Task 列表

| Task | 内容摘要 | 消除的写死项 | 状态 |
|---|---|---|---|
| [T01](T01-受控私网放行与可配置网络策略.md) | 受控私网白名单（Host/CIDR）、可配置探测参数与只读 POST 探测支持 | H01、H05 | DRAFT |
| [T02](T02-可插拔鉴权SPI与契约单一真源重构.md) | `ApiAuthStrategy` SPI、统一 Token 缓存与 401/失效刷新、`ApiAuthProviderRegistry` 唯一真源 | H02、H03 | DRAFT |
| [T03](T03-通用业务响应校验与POST请求体及Body分页游标.md) | 通用 `responsePolicy`、`bodyTemplate` JSON 序列化修复、Body 分页/游标注入与 `recordPath` 语义对齐 | H04、H06、H07 | DRAFT |
| [T04](T04-API落库快照模式与多形态时间游标.md) | `landing.writeMode`（`append_dedup` / `replace_snapshot`）与 `CursorTracker` 自定义时间格式/时区 | H08、H09 | DRAFT |

---

## 3. 测试方法

### 3.1 测试分层与执行命令

所有重构均在本机通过自动化测试验证，**不得依赖远程环境或跳过既有回归**：

1. **后端单元测试与本地 Mock HTTP 测试**（使用 JUnit 5 + JDK `HttpServer` / WireMock / Mock `HostAddressResolver`）：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test \
     -Dtest="ApiHttpEngineTest,ApiAuthProviderRegistryTest,ApiHttpSourceConnectorTest,ApiSourceConfigNormalizerTest,ApiConnectorContractResourceTest,CursorTrackerTest,JsonPathLiteTest,ConnectorCapabilityServiceTest"
   ```
2. **PostgreSQL 真实库落库与事务回滚集成测试**（使用本机/Testcontainers PostgreSQL 实例，覆盖 `replace_snapshot` 原子替换与异常回滚）：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test \
     -Dtest="ApiRawLandingServiceTest,ApiIngestionExecutorTest"
   ```
3. **契约回归与全量 `dts-ingestion` API 包回归**：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test -Dtest="com.yuzhi.dts.ingestion.service.etl.api.*Test,ApiConnectorContractResourceTest"
   ```

### 3.2 核心测试用例矩阵

| 用例编号 | 覆盖项 | 测试场景与输入条件 | 断言与通过标准 |
|---|---|---|---|
| **S1-TC01** | H01 受控私网放行 | 默认配置（`allowedPrivateHosts/Cidrs` 为空）请求 `10.1.2.3`、`192.168.1.10`、`127.0.0.1` | 全部抛出 `API_RUNTIME_BLOCKED_URL`（默认安全不退化） |
| **S1-TC02** | H01 私网白名单命中 | 配置 `allowedPrivateCidrs=10.10.0.0/16` 或 `allowedPrivateHosts=erp.intra.local`，解析至 `10.10.1.8` | 请求放行并通过 `PinnedDnsResolver` 绑定解析 IP 发起调用；未在白名单的 `10.20.1.8` 仍被拒绝 |
| **S1-TC03** | H01 高危地址强拒绝 | 即使配置了宽泛白名单，目标解析为 `169.254.169.254`（链路本地/云元数据）、`0.0.0.0` 或组播地址 | 始终拒绝并抛出 `API_RUNTIME_BLOCKED_URL` |
| **S1-TC04** | H02 SPI 单一真源 | 对比 `ApiAuthProviderRegistry.listDescriptors()`、`ConnectorCapabilityService` 能力列表与 `ApiHttpEngine` 已注册 Strategy | 三者 Provider ID 集合与 `enabled` 状态完全一致；注入自定义测试 `ApiAuthStrategy` Bean 后无需修改引擎代码即可生效 |
| **S1-TC05** | H03 Token 刷新通用化 | OAuth2 / JWT / 自定义 Token Strategy 分别收到 HTTP 401 或命中 `tokenInvalidCodes` | 均触发一次 `invalidateToken` 并重新获取 Token 重试，重试成功后正常返回；再次失败立即终止不死循环；TTL/刷新提前量按配置覆盖生效 |
| **S1-TC06** | H04 HTTP 200 业务失败拦截 | 配置 `responsePolicy(successPath=$.success, successValues=[true], codePath=$.code, successCodes=["1000000000"], messagePath=$.message)`，Mock 返回 HTTP 200 + `{"success":false,"code":"ERR01","message":"权限不足","data":{"datas":[]}}` | 引擎**不**视为空页成功，而是抛出 `ApiHttpException` 且错误消息包含 `"权限不足"` 与 `"ERR01"` |
| **S1-TC07** | H05 POST 连通测试与探测限额 | 配置 `testProbe.timeout=15s`、`maxResponseBytes=4MB`，调用 `POST /api/ingestion/api/test-connection` 传入 `method=POST`、`bodyTemplate={"k":"v"}`、`recordPath=data.datas` | 成功发 POST 请求并带合法 JSON 请求体，返回前 5 条 `sampleRecords`；传入 `PUT`/`DELETE` 仍被 400 拒绝；覆盖 `baseUrl`/`headers`/`secrets` 仍被 400 拒绝 |
| **S1-TC08** | H06 Body 序列化与 Body 分页 | `bodyTemplate` 分别为 String `"{}"` 与 `Map.of("org","01")`，配置 `pagination={type:"page", injectInto:"body", pageParam:"pageInfo.pageIndex", sizeParam:"pageInfo.pageSize", pageSize:2}` | 第 1 页发出合法 JSON `{"org":"01","pageInfo":{"pageIndex":1,"pageSize":2}}`（绝不出现 `{org=01}`），第 2 页递增至 `pageIndex:2`，第 3 页返回空数组停止 |
| **S1-TC09** | H07 `recordPath` 根数组对齐 | 响应体为根数组 `[{"id":1},{"id":2}]`，`recordPath` 分别传 `""`、`null`、`"$"` | 均正确提取 2 条记录；响应为非数组对象且 `recordPath` 留空时给出明确解析错误而非静默吞成 0 条 |
| **S1-TC10** | H08 `replace_snapshot` 原子替换 | 第 1 批写入 3 行（A/B/C）；第 2 批全量同步（A 修改为 A'，B 不变，C 删除，新增 D） | 提交后目标表 `_dts_source_resource` 精确保留 3 行（A'/B/D），旧 A 与已删 C 清除；同一张表下其他 `_dts_source_resource` 数据不受影响 |
| **S1-TC11** | H08 `replace_snapshot` 失败回滚 | 第 2 批在翻页中途失败或暂存超限中断，未到达 `publish` | 目标表保留第 1 批完整 3 行（A/B/C），不出现空表或半截数据 |
| **S1-TC12** | H08 `append_dedup` 向后兼容 | 不传 `landing.writeMode`（默认）执行两轮重复与变更采集 | 行为与重构前 100% 一致（内容哈希去重追加，保留历史版本） |
| **S1-TC13** | H09 自定义时间格式游标 | `cursor={type:"datetime", field:"ts", dateFormat:"yyyy-MM-dd HH:mm:ss", timeZone:"Asia/Shanghai", lookbackSeconds:300}`，样本含 `2026-11-16 10:55:50` 与 `2026-11-16 10:57:40` | 正确推进最大游标为 `2026-11-16 10:57:40`，下轮带 300s 回看注入 `2026-11-16 10:52:40`；原 ISO-8601 与 epoch 用例保持全通过 |

---

## 4. 完成标准

- [ ] H01～H09 全部重构完成，代码中无新增硬编码业务参数；
- [ ] 修改前完成涉及类的 GitNexus `impact` 分析并处理高风险调用链；
- [ ] 上述 S1-TC01～S1-TC13 全部有自动化测试覆盖且本机全绿，原有 `dts-ingestion` API 测试套件零回归。
