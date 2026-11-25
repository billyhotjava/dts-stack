# F9/S2：用友 YonBIP OPM 协议插件与配置化适配

归属：[F9 用友 ERP 接入与 API 采集引擎去硬编码重构](../../README.md) · 状态：**DRAFT** · 优先级：P0 · 依赖：S1/T02、S1/T03

---

## 1. 使用场景与配置化设计

基于 S1 重构后的 `ApiAuthStrategy` SPI，以**独立可插拔鉴权插件 `yonbipOpm`** 的形态纯净实现用友 YonBIP/NCC OPM 开放平台鉴权与报文加解密协议（对应 `demo/src/OpenAPIUtil-1.0.0.jar` 的 `APICurUtils`）。

**反硬编码设计红线**：
- 绝不在代码中写死 `nccloud/api/pim/bi/queryData`、`S001`、`BI`、`data.datas`、`1000000000` 或任何真实凭据；
- 鉴权插件的每一项协议参数均通过 `ApiAuthProviderDescriptor` 向前端声明，支持按连接配置与覆盖：

| 配置项 | 必填 | 默认值（可覆盖） | 存储方式 | 说明 |
|---|---|---|---|---|
| `tokenPath` | 否 | `/nccloud/opm/accesstoken` | 普通配置 | 获取令牌的相对路径（或同源/白名单 URL） |
| `grantType` | 否 | `client_credentials` | 下拉选择 | 支持 `client_credentials`、`password` |
| `bizCenter` | 是 | — | 普通配置 | 账套编码（如测试 `S001`） |
| `clientId` | 是 | — | 普通配置 | 第三方应用编码（如 `BI`） |
| `clientSecret` | 是 | — | `secretRef`（密文） | 应用密钥，用于 RSA 加密与签名 |
| `publicKey` | 是 | — | 普通配置 / 文本域 | X.509 Base64 公钥（用于加密与签名加盐） |
| `secretLevel` | 否 | `L0` | 下拉选择 | `L0` 明文、`L1` AES-CTR、`L2` GZIP、`L3` 压缩后加密、`L4` 加密后压缩 |
| `username` / `password` | 条件 | — | `password` 为 `secretRef` | 仅 `grantType=password` 时使用 |
| `tokenFieldPath` | 否 | `data.access_token` | 高级可选 | 令牌响应 JSON 路径 |
| `securityKeyFieldPath` | 否 | `data.security_key` | 高级可选 | 对称密钥响应 JSON 路径（`L1`/`L3`/`L4` 用） |
| `expiresInFieldPath` | 否 | `data.expires_in` | 高级可选 | 有效期秒数路径（缺失时取 `ApiProperties.Auth` 默认 TTL） |
| `extraHeadersJson` | 否 | `{"repeat_check":"Y","ucg_flag":"y"}` | 高级可选 | OPM 附加协议头（默认对齐官方 SDK，可按网关差异改写或置空） |

---

## 2. Task 列表

| Task | 内容摘要 | 状态 |
|---|---|---|
| [T01](T01-OPM加解密签名核心与官方JAR向量对拍.md) | 纯 JDK 21 实现 RSA-OAEP-SHA256 分块加密、`SHA1PRNG`+SHA-256 签名、AES/CTR/NoPadding 加解密、GZIP 压缩解压，并与官方 JAR 做字节级对拍测试 | DRAFT |
| [T02](T02-OPM令牌生命周期与L0-L4报文加解密插件.md) | 实现 `YonbipOpmAuthStrategy`（取 Token、缓存、过期/失效刷新、请求签名、L0～L4 加解密、连接探活 `probeConnection`）并注册至 `ApiAuthProviderRegistry` | DRAFT |
| [T03](T03-用友示例凭据脱敏与安全基线检查.md) | 对仓库 `worklog/v2.2.4/s10/req/erp/demo/src/OpenAPITest.java` 中疑似真实凭据脱敏，核查日志/错误信息零密钥泄露 | DRAFT |

---

## 3. 测试方法

### 3.1 测试分层与执行命令

1. **官方 JAR 字节级交叉对拍测试（核心验收手段，test-only 校验）**：
   - 将 `worklog/v2.2.4/s10/req/erp/demo/src/OpenAPIUtil-1.0.0.jar` **仅作为测试类路径（或通过 `URLClassLoader` 在单元测试内加载，严禁加入 `pom.xml` 编译/运行依赖）**，与我方纯 JDK 21 `YonbipOpmCrypto` 执行同一批测试向量交叉验证：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmCryptoParityTest,YonbipOpmAuthStrategyTest"
   ```
2. **协议全链路本地 Mock OPM 服务端测试**：
   - 在单测中启动本地嵌入式 HTTP/HTTPS 服务模拟 `/nccloud/opm/accesstoken`（严格校验 RSA 解密后的 `client_secret` 与 `signature`）与业务端点（严格校验 `access_token`、`client_id`、`signature` 及 `L0`～`L4` 报文），使用 `example.json` 作为业务响应体验证完整调用：
   ```bash
   mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmEndToEndTest"
   ```
3. **安全与日志脱敏静态/动态检查**：
   - 断言失败异常消息、测试日志、任务执行 `metrics` 中均不含明文 `clientSecret`、`access_token`、`security_key` 与 `password`。

### 3.2 核心测试用例矩阵

| 用例编号 | 测试类型 | 测试场景与输入条件 | 断言与通过标准 |
|---|---|---|---|
| **S2-TC01** | 官方 JAR 签名对拍 | 用 5 组不同测试向量（含空 Body `""`、`"{}"`、含中文 JSON Body、多字段 JSON、取 Token 拼接串）分别调用我方 `YonbipOpmCrypto.sign()` 与 `OpenAPIUtil-1.0.0.jar` 的 `SHA256Util.getSHA256()` | 5 组输出 64 位十六进制 SHA-256 签名**逐字符 100% 一致**；验证强制 UTF-8 编码不受 JVM `-Dfile.encoding` 影响 |
| **S2-TC02** | RSA 加解密互验 | 生成 2048-bit RSA 密钥对，输入短串（20 字节）与超分块长串（200 字节 > 117 字节分块上限），分别由我方加密并用官方 JAR `Decryption.priDecrypt` 解密，再反向互验 | 双向解密还原与原文 100% 一致；验证 `URLEncoder` 编码后服务端可正常 URL Decode 解密 |
| **S2-TC03** | AES-CTR & GZIP 对拍 | 对含中文与大体积 JSON（直接使用 `example.json` 141KB 原文）分别测试 `L0`/`L1`/`L2`/`L3`/`L4` 五种安全等级的请求编码与响应解码，并与官方 JAR `Encryption.symEncrypt`/`Decryption.symDecrypt`/`CompressUtil.gzip*` 互验 | 五个安全等级双向加解密/解压结果与原文逐字符一致，无中文乱码 |
| **S2-TC04** | Token 缓存与刷新 | 连续发起 3 次业务查询（含多页翻页） | 第 1 次调用 1 次 `tokenPath` 并缓存，第 2～3 次命中缓存不重复取 Token；Token 临近过期（`< refreshSkew`）自动刷新 |
| **S2-TC05** | 业务码失效重登重试 | Mock 业务端点第 1 次返回 HTTP 200 + `{"success":false,"code":"TOKEN_EXPIRED","message":"token失效"}`（配置在 `responsePolicy.tokenInvalidCodes`），第 2 次换新 Token 后返回 `example.json` | 引擎自动清缓存重新换取 Token 并重试 1 次，最终成功提取 115 条记录；若第 2 次仍失效则明确报鉴权错误停止 |
| **S2-TC06** | 参数全配置化验证 | 修改 `tokenPath=/custom/opm/token`、`extraHeadersJson={"repeat_check":"N"}`、`grantType=password`、`secretLevel=L3` | 实际发出请求的 URL、Header、Form 参数与报文转换全部严格随配置变化，无任何硬编码残留 |
| **S2-TC07** | 连接探活 `probeConnection` | 在连接管理页触发对 `yonbipOpm` 连接的连通测试 | 调用配置的 `tokenPath` 完成鉴权验证并返回 `connected=true, authOk=true`（不访问硬编码 `/`）；密钥错误时返回明确鉴权失败信息且不泄露明文密钥 |
| **S2-TC08** | 凭据脱敏基线 | 扫描 `worklog/v2.2.4/s10/req/erp/demo/src/OpenAPITest.java` 与测试日志 | 源码中无真实 `app_secret`/`public_key`/手机号；运行错误日志中 `clientSecret`/`access_token` 均被脱敏或省略 |

---

## 4. 完成标准

- [ ] `OpenAPIUtil-1.0.0.jar` 未进入任何生产 `pom.xml` 或交付镜像；
- [ ] S2-TC01～S2-TC08 全部自动化通过，尤其是官方 JAR 字节级对拍测试全绿；
- [ ] `OpenAPITest.java` 凭据脱敏完成并通知用友核查轮换。
