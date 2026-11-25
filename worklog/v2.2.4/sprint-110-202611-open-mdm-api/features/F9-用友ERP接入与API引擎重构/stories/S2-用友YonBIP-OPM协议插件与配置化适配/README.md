# F9/S2：用友 YonBIP OPM 协议插件与配置化适配

归属：[F9 用友 ERP 接入与 API 采集引擎去硬编码重构](../../README.md) · 状态：**DRAFT** · 优先级：P0 · 依赖：S1/T02、S1/T03

---

## 1. 使用场景与配置化设计

基于 S1 的 `ApiAuthStrategy` SPI 增加 `yonbipOpm`。首期以 `OpenAPITest.java` 调用的 `APICurUtils` 默认组合 `client_credentials` + `L0` 做联调。用友须确认目标环境及版本、令牌地址和请求、HTTPS 链路、有效期、失效响应及业务查询报文，并提供脱敏请求响应。样件只有单次明细查询，分页、增量与全量覆盖按 S4 单独验证。

SDK 中的 `password`、续令牌及 `L1`～`L4` 属于后续可选能力。用友提出现实需要并提供对应报文和验签样例后再启用。

业务地址、账套与应用编码、数据路径、业务状态码及凭据由连接和资源配置提供。鉴权参数通过 `ApiAuthProviderDescriptor` 向前端声明。

| 配置项 | 必填 | 默认值（可覆盖） | 存储方式 | 说明 |
|---|---|---|---|---|
| `tokenPath` | 否 | `/nccloud/opm/accesstoken` | 普通配置 | 相对路径或 S1 策略允许的 HTTPS 地址 |
| `grantType` | 否 | `client_credentials` | 下拉选择 | 首期只开放该授权模式 |
| `bizCenter` | 是 | — | 普通配置 | 用友为目标环境配置的账套编码 |
| `clientId` | 是 | — | 普通配置 | 用友为目标环境配置的应用编码 |
| `clientSecret` | 是 | — | `secretRef`（密文） | 应用密钥，参与取令牌的 RSA 加密与签名 |
| `publicKey` | 是 | — | 普通配置 / 文本域 | X.509 Base64 公钥（用于加密与签名加盐） |
| `secretLevel` | 否 | `L0` | 下拉选择 | 首期只开放 `L0`，业务 JSON 由 HTTPS 传输 |
| `tokenFieldPath` | 否 | `data.access_token` | 高级可选 | 令牌响应 JSON 路径 |
| `expiresInFieldPath` | 条件 | — | 高级可选 | 按真实报文配置有效期秒数路径；无字段时使用用友确认的缓存有效期 |
| `extraHeadersJson` | 否 | `{"repeat_check":"Y","ucg_flag":"y"}` | 高级可选 | OPM 附加协议头（默认对齐官方 SDK，可按网关差异改写或置空） |

---

## 2. Task 列表

| Task | 内容摘要 | 状态 |
|---|---|---|
| [T01](T01-OPM加解密签名核心与官方JAR向量对拍.md) | RSA-OAEP-SHA256 独立互验、`SHA1PRNG` + SHA-256 签名对拍及 L0 报文 | DRAFT |
| [T02](T02-OPM令牌生命周期与L0-L4报文加解密插件.md) | 实现已确认模式的换令牌、按连接隔离缓存、失效恢复、请求签名及真实探活 | DRAFT |
| [T03](T03-用友示例凭据脱敏与安全基线检查.md) | 通报并核查已提交的疑似凭据，脱敏仓库样件、验收数据和日志 | DRAFT |

---

## 3. 测试方法

### 3.1 测试分层与执行命令

1. **签名向量对拍与 RSA-OAEP 互验**
   - 将 `worklog/v2.2.4/s10/req/erp/demo/src/OpenAPIUtil-1.0.0.jar` 仅用于本机测试，按 T01 校验签名、RSA 解密还原和 SDK 已知限制。
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmCryptoParityTest,YonbipOpmAuthStrategyTest"
   ```
2. **协议全链路本地 Mock OPM 服务端测试**
   - Mock 独立校验令牌请求的实际参数、RSA 解密与签名，以及业务请求的 `access_token`、`client_id`、`signature` 和 L0 报文。用脱敏样例或合成数据，并在 S4 留存真实联调证据。
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmEndToEndTest"
   ```
3. **安全与日志脱敏静态/动态检查**：
   - 断言失败异常消息、测试日志、任务执行 `metrics` 中均不含明文 `clientSecret`、`access_token`、`security_key` 与 `password`。

### 3.2 核心测试用例矩阵

| 用例编号 | 测试类型 | 测试场景与输入条件 | 断言与通过标准 |
|---|---|---|---|
| **S2-TC01** | SDK 签名对拍 | 用空 Body、`{}`、含中文或多字段 JSON 及取令牌输入验证实际签名原文 | 签名确定性部分与同一向量的 SDK 结果逐字符一致，独立检查令牌和业务签名原文 |
| **S2-TC02** | RSA-OAEP 互验 | 临时 2048 位密钥验证短串、117 字节边界及 200 字节多块数据 | SDK 和 DTS 公钥加密输出分别由独立 JDK 私钥实现解密还原；单次 URL 编码后解码可还原密文 |
| **S2-TC03** | L0 报文 | 使用脱敏或合成的含中文 JSON，验证请求与响应 | JSON 字节以 UTF-8 传输，实际发送的 Body 与签名时一致 |
| **S2-TC04** | 缓存、到期与轮换 | 并发、多次调用、两个配置相同的连接、更换凭据、旧请求迟到 | 同一连接和凭据代次共用有效令牌，跨连接及轮换后重新取令牌，旧响应不能清除新令牌 |
| **S2-TC05** | 鉴权失败 | Mock 返回 HTTP 401 空体或网关错误，或用友确认的业务失效码 | 首次可重放的只读查询换令牌重试一次，仍失败则报告鉴权错误；一般业务失败按业务错误处理 |
| **S2-TC06** | 配置与受控传输 | 调整令牌路径和附加协议头，分别验证允许地址、非法目的地与不受信证书 | 发出的 URL/Query/Header 与配置一致；未获准地址、身份标头覆盖及证书错误在发出凭据前被拦截 |
| **S2-TC07** | 连接探活 | 已有有效令牌时修改保存的凭据并测试连接 | 探活实际使用当前配置向令牌端点认证；错密钥报告失败，错误信息脱敏 |
| **S2-TC08** | 凭据和样件处置 | 核对 Java 样例、F9 文档、测试数据以及错误日志 | 当前受审文件和日志通过脱敏检查，既有提交中的疑似凭据有用友核查及轮换回执或明确待办 |

---

## 4. 完成标准

- [ ] `OpenAPIUtil-1.0.0.jar` 未进入任何生产 `pom.xml` 或交付镜像；
- [ ] S2-TC01～S2-TC08 对应的自动化检查和人工凭据核查通过，S4 留存用友测试端证据；
- [ ] Java 样例、F9 文档与测试输入完成脱敏，疑似凭据的核查和轮换结论已归档。
