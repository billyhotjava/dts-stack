# F9/S1：DTS API 采集引擎去硬编码重构

归属：[F9 用友 ERP 接入与 API 采集引擎去硬编码重构](../../README.md) · 状态：**DRAFT** · 优先级：P0

---

## 1. 使用场景与重构范围

H01～H09 记录了现有采集限制。首期按 S4/T02 确认的单个用友只读明细接口实施，优先保证授权、请求和快照发布可验证。

- 网络准入和探测按 T01 处理，现有出站限制默认生效。
- T02 在现有鉴权注册表接入 OPM，统一托管密钥的字段定义和受限传输。保持存量鉴权及其错误语义。
- T03 先支持已确认的 POST JSON 与业务响应校验。动态 Body 分页、游标注入和通用根数组处理保留为候选。
- T04 先验证按任务和资源替换完整快照。多格式游标、历史补采与增量在源端契约明确后评估。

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

本机验证首期改动、既有鉴权与落库回归。正式整栈运行见 S4。

1. **后端单元测试与本地 Mock HTTP 测试**（使用 JUnit 5 + JDK `HttpServer` / WireMock / Mock `HostAddressResolver`）：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test \
     -Dtest="ApiHttpEngineTest,ApiAuthProviderRegistryTest,ApiHttpSourceConnectorTest,ApiSourceConfigNormalizerTest,ApiConnectorContractResourceTest,CursorTrackerTest,JsonPathLiteTest,ConnectorCapabilityServiceTest"
   ```
2. **PostgreSQL 真实库落库与事务回滚集成测试**（使用本机/Testcontainers PostgreSQL 实例，覆盖 `replace_snapshot` 原子替换与异常回滚）：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion -am verify
   ```
3. **契约回归与全量 `dts-ingestion` API 包回归**：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test -Dtest="com.yuzhi.dts.ingestion.service.etl.api.*Test,ApiConnectorContractResourceTest"
   ```

### 3.2 核心测试用例矩阵

| 用例编号 | 覆盖项 | 测试场景与输入条件 | 断言与通过标准 |
|---|---|---|---|
| **S1-TC01** | 默认出站限制 | 执行、鉴权或探测使用未经批准的私网连接 | 拒绝，维持现有出站边界 |
| **S1-TC02** | 精确网络准入 | 批准连接访问绑定的 HTTPS 目的。换连接、环境、目的端口或解析到不合规地址 | 批准路径成功，其余拒绝。固定 DNS 和 TLS 检查覆盖所有请求 |
| **S1-TC03** | 高危地址限制 | 指向不可豁免地址的请求 | 始终拒绝 |
| **S1-TC04** | 鉴权字段与凭据 | 注册 OPM、保存及轮换单项密钥、运行时读取 | 能力与字段契约一致。未改密钥保留，明文配置与跨部门使用被拒绝 |
| **S1-TC05** | 令牌与原行为 | 现场确认的 OPM 失效条件、连接或凭据版本变化、既有连接兼容 | OPM 只在允许条件下重新认证并重试一次，探活使用当前凭据。既有鉴权行为按基线验证 |
| **S1-TC06** | HTTP 200 业务失败 | 使用配置的成功和状态码判断，响应含失败和敏感诊断 | 采集失败，原快照保留。用户和执行日志只记录允许的脱敏摘要 |
| **S1-TC07** | 授权探测 | 调用连接级探活和已登记只读资源的 POST 预览 | 后端读取凭据前校验调用人和资源。越权、任意请求覆盖及超限被拒绝 |
| **S1-TC08** | JSON 请求 | 对确认的 POST 渲染规范 JSON 并以实际发送的明文计算签名 | 结构化对象和已有合法模板保持正确。动态 Body 注入列候选 |
| **S1-TC09** | 记录提取 | 使用确认的数组路径，验证现有配置及非法记录结构 | 语义和契约明确，通用根数组自动提取列候选 |
| **S1-TC10** | 快照归属和顺序 | 两轮替换，同表另一任务使用同名资源，旧批次晚到，合法同值行 | 只覆盖获准的任务与资源，保留源记录的出现次数和其他任务数据，旧批次不得覆盖新批次 |
| **S1-TC11** | 快照完整性 | 非空成功体缺页、总数不符、范围变化、异常与取消 | 发布前拒绝不完整批次并保留最近成功快照。明确合法空批次的授权和证据 |
| **S1-TC12** | 模式兼容 | 默认追加、增量和回补尝试配置覆盖、已有数据归属不清 | 默认追加行为兼容，禁止越范围替换 |
| **S1-TC13** | 多格式时间游标（候选） | 真实增量及回补契约确定后测试北京时间、ISO-8601 和 epoch | 使用确认格式生成游标及窗口上下界，回补不改变日常水位 |

---

## 4. 完成标准

- [ ] 首期采集切片的授权、业务响应、完整快照和失败保留通过验证，其他能力按实际协议和本期容量跟踪。
- [ ] 修改前完成涉及类的 GitNexus `impact` 分析并处理高风险调用链；
- [ ] 首期用例在本机留证。现有 API 任务回归以同基线比较并处理新增失败。
