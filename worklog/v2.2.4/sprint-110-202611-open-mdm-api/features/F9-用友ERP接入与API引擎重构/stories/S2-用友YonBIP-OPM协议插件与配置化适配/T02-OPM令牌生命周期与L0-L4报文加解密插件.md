# F9/S2/T02：OPM 令牌生命周期与 L0～L4 报文加解密插件

归属：[F9](../../README.md) / [S2](README.md) · 类型：后端开发（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与实现内容

实现并注册 `YonbipOpmAuthStrategy`（实现 S1/T02 定义的 `ApiAuthStrategy`），通过纯配置驱动完成用友 OPM 全生命周期认证与请求处理：

1. **契约声明（`descriptor()`）**：
   - `id = "yonbipOpm"`，`label = "用友 YonBIP/NCC OpenAPI (OPM)"`，`enabled = true`；
   - 声明全部可配置字段（`tokenPath`、`grantType`、`bizCenter`、`clientId`、`clientSecret[sensitive]`、`publicKey`、`secretLevel`、`username`、`password[sensitive]`、`tokenFieldPath`、`securityKeyFieldPath`、`expiresInFieldPath`、`extraHeadersJson`），包含默认值与说明，供前端动态渲染。
2. **令牌获取与缓存管理**：
   - 支持 `client_credentials` 与 `password` 两种授权模式；
   - 按 `APICurUtils` 协议将参数拼装到 `tokenPath` 的 URL Query 并以 `POST application/x-www-form-urlencoded` 空 Body 发送，复用 `ApiHttpEngine` 的固定 DNS（防重绑定）、私网白名单校验、TLS/自定义 CA 与超时控制；
   - 响应解析严格校验 `success != false` 并按配置的 `tokenFieldPath`、`securityKeyFieldPath`、`expiresInFieldPath` 提取令牌与对称密钥；
   - 按 `baseUrl | tokenPath | bizCenter | clientId | grantType | username` 缓存，提前 `refreshSkew` 刷新；支持并发请求锁/防击穿（`compute` / per-key lock 避免并发重复换 Token）。
3. **业务请求签名与报文转换（`prepareRequest` / `decodeResponse`）**：
   - **严格保持签名顺序**：先对最终明文 JSON Body（包含由 S1/T03 注入的动态分页/游标参数）计算 `signature = sign(clientId + rawBody + publicKey, publicKey)`；
   - 再按 `secretLevel` 对 Body 做 `L0`～`L4` 加密/压缩；
   - 注入请求头：`access_token`、`client_id`、`signature`，以及配置化的 `extraHeadersJson`（默认 `repeat_check=Y`、`ucg_flag=y`，允许用户清空或自定义）；
   - 收到响应后按 `secretLevel` 解密/解压，再交还 `ApiHttpEngine` 执行 `responsePolicy` 校验与记录提取。
4. **连接探活（`probeConnection`）与失效刷新（`invalidateOnAuthFailure`）**：
   - 连接管理页“测试已保存连接”对 `yonbipOpm` 连接直接调用换取 Token 流程验证连通性与凭据有效性（无需向 `/` 发必败请求）；
   - HTTP 401 或命中 `responsePolicy.tokenInvalidCodes` 时清除当前缓存条目并允许重取重试一次。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmAuthStrategy.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmAuthStrategyTest.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmEndToEndTest.java`

---

## 3. 测试方法与验证标准

- 对应 **S2-TC04、S2-TC05、S2-TC06、S2-TC07**：
  1. 嵌入式本地 Mock OPM 服务实现真实 RSA 私钥解密与签名验签，只有完全通过服务端验签才返回 `access_token`、`security_key` 与业务数据；
  2. 测试 `client_credentials` 与 `password` 两种模式、自定义 `tokenPath`、`extraHeadersJson`、`L0`～`L4` 五种安全等级；
  3. 测试 Token 缓存命中、自然过期自动刷新、HTTP 401 及 HTTP 200 业务码 `TOKEN_EXPIRED` 刷新重试一次、连续两次失败明确报错；
  4. 测试 `probeConnection` 正常成功与错密钥/错账套/超时失败返回脱敏提示。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test \
    -Dtest="YonbipOpmAuthStrategyTest,YonbipOpmEndToEndTest"
  ```
- **完成标准**：所有用例通过；确认 `ApiAuthProviderRegistry` 与 `ConnectorCapabilityService` 自动暴露 `yonbipOpm`。
