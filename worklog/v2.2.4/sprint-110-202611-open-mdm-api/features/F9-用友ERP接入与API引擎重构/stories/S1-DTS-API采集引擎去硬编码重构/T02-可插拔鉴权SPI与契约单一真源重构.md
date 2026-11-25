# F9/S1/T02：可插拔鉴权 SPI 与契约单一真源重构

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端重构（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与重构内容

消除 H02、H03 中的多处写死鉴权清单与 `if/else` 耦合：

1. **抽象可插拔 `ApiAuthStrategy` SPI**：
   - 在 `com.yuzhi.dts.ingestion.service.etl.api.auth` 包下定义核心接口：
     - `String providerId()`
     - `ApiAuthProviderDescriptor descriptor()`（声明字段名、类型、必填、敏感标记、默认值、下拉选项、说明，直接供契约接口输出）
     - `AuthPreparedRequest prepareRequest(AuthExecutionContext ctx)`：在最终 URI、Header、明文 Body 构造完成后介入，可返回需追加的 Header / Query 参数以及变换后的请求体（如加密/压缩）和单次请求上下文（如本次对称密钥 `security_key`）
     - `byte[] decodeResponse(byte[] rawBody, AuthExecutionContext ctx, AuthPreparedRequest prepared)`：默认原样透传；支持加密/压缩协议解密解压响应体
     - `boolean invalidateOnAuthFailure(AuthExecutionContext ctx)`：收到 HTTP 401 或命中 `responsePolicy.tokenInvalidCodes` 时清缓存并返回是否允许重取重试
     - `AuthProbeResult probeConnection(AuthExecutionContext ctx)`：支持连接管理页“测试已保存连接”在不写死 `GET /` 的情况下校验鉴权可达（如成功换取 Token）
2. **迁移现有 6 种内建鉴权至独立 Strategy Bean**：
   - `NoneAuthStrategy`、`ApiKeyAuthStrategy`、`BearerTokenAuthStrategy`、`BasicAuthStrategy`、`OAuth2ClientCredentialsAuthStrategy`、`JwtLoginAuthStrategy`；
   - 预留未启用的 `mtls` / `customSignature` 占位由注册表集中管理，避免散落多处。
3. **单一真源收口**：
   - `ApiAuthProviderRegistry` 通过 Spring 注入 `List<ApiAuthStrategy>` 自动装配，提供 `listDescriptors()`、`findDescriptor(id)`、`findStrategy(id)`；
   - `ApiHttpEngine` 删除写死的 `SUPPORTED_AUTH_PROVIDERS` 与 400+ 行硬编码鉴权 `if/else` 分支，改为委托 `ApiAuthProviderRegistry.findStrategy(provider)` 执行；
   - `ConnectorCapabilityService.apiAuthProviderConstraints()` 删除写死的 8 行 `Map.of(...)`，直接从 `ApiAuthProviderRegistry.listDescriptors()` 派生；
   - 将写死的 `DEFAULT_JWT_TOKEN_TTL = 30m` 与 `JWT_REFRESH_SKEW = 60s` 迁入 `ApiProperties.Auth` 可配置项，并允许单个连接的 `auth` 配置覆盖。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/auth/**`（新增 SPI 与内建 Strategy）
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiAuthProviderRegistry.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiHttpEngine.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ConnectorCapabilityService.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/config/ApiProperties.java`

---

## 3. 测试方法与验证标准

- **单元测试与回归**（`ApiAuthProviderRegistryTest`、`ConnectorCapabilityServiceTest`、`ApiHttpEngineTest`）：
  1. 对应 **S1-TC04**：验证 `ApiAuthProviderRegistry`、`ConnectorCapabilityService` 与 `ApiHttpEngine` 支持列表完全一致；注册一个测试桩 `DummyCustomAuthStrategy` 后，无需修改 `ApiHttpEngine` 即可完成 Header 注入、Body 转换、响应解码全流程。
  2. 对应 **S1-TC05**：验证 `jwtLogin`、`oauth2ClientCredentials` 及自定义 Token Strategy 在 HTTP 401 时均只清缓存重试 1 次；验证 `ApiProperties.Auth` 自定义默认 TTL 与刷新提前量生效；验证 `none`/`apiKey`/`bearerToken`/`basic` 全部原有行为零回归。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test \
    -Dtest="ApiAuthProviderRegistryTest,ConnectorCapabilityServiceTest,ApiHttpEngineTest"
  ```
- **完成标准**：修改前完成 GitNexus `impact`；所有既有 API 鉴权用例与新增 SPI 用例全部通过。
