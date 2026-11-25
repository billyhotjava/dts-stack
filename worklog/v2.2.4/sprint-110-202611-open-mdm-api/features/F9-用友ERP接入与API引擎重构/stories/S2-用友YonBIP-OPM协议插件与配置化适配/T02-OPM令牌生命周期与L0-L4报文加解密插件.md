# F9/S2/T02：OPM 令牌、请求签名与 L0 业务插件

归属：[F9](../../README.md) / [S2](README.md) · 类型：后端开发（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与实现内容

实现并注册 S1/T02 的 `YonbipOpmAuthStrategy`。首期实现用友样件中的 `client_credentials` + `L0`，以真实测试端的脱敏协议确认开通。

1. **契约声明（`descriptor()`）**：
   - `id = "yonbipOpm"`，`label = "用友 YonBIP/NCC OpenAPI (OPM)"`，`enabled = true`；
   - 在契约中声明首期连接配置，按 S2 配置表做前端渲染和后端校验。固定认证标头由策略提供，`extraHeadersJson` 仅允许补充或覆盖附加协议标头。
2. **令牌获取与缓存管理**：
   - 按样件以空 Body 发送 `POST application/x-www-form-urlencoded`。Query 包含 `grant_type=client_credentials`、`client_id`、`biz_center`、RSA 加密且按 Query 单次编码的 `client_secret` 和 `signature`。令牌签名输入由应用编码、原始应用密钥和公钥文本按 SDK 顺序构成。
   - 仅向 S1 策略批准的 HTTPS 令牌及业务端点携带凭据。两次调用均复用受控 DNS、地址校验、自定义 CA、禁重定向和超时机制。样件中的 HTTP 地址用于协议参考，现场凭据应通过 HTTPS，或经甲方确认的受控 TLS 代理接入。
   - 严格验证用友确认的令牌成功响应及非空令牌字段。按已确认的有效期字段或配置期限提前换令牌。有效期未确认时仅在单次执行内复用令牌，具体失效恢复按联调结果确认。
   - 缓存键绑定托管连接 ID 和认证配置版本，秘密引用的轮换须带来新的版本或主动失效。地址、账套和应用字段相同的不同连接拥有独立缓存。同一版本合并并发换令牌，失效时只清理本次请求使用的旧令牌，避免迟到响应清掉新一代令牌。
3. **业务请求签名与响应校验（`prepareRequest` / `decodeResponse`）**：
   - 对最终 UTF-8 JSON Body 计算 `signature = sign(clientId + rawBody + publicKey, publicKey)`。首期 L0 发送该 Body，以连接配置添加认证和附加标头。分页和游标以用友后续确认的协议为准。
   - 先按 HTTP 状态处理 401，再解析业务成功和失效码。HTTP 401 可能为空响应或由网关直接返回。后续安全等级需核实业务错误报文是否与成功报文使用同样的封装。
4. **连接探活（`probeConnection`）与失效刷新（`invalidateOnAuthFailure`）**：
   - 连接管理页用当前保存的凭据向令牌端点实际认证，即使该连接已有缓存。探活结果反映本次认证。
   - HTTP 401 或命中用友确认并显式配置的 `responsePolicy.tokenInvalidCodes` 时，仅对可重放的只读查询重新取令牌并重试一次。重复失败以脱敏鉴权错误终止。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmAuthStrategy.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmAuthStrategyTest.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmEndToEndTest.java`

---

## 3. 测试方法与验证标准

- 对应 **S2-TC04、S2-TC05、S2-TC06、S2-TC07**
  1. 用独立私钥解密和签名向量构造 Mock 验证方，检查最终 Query、Header 和实际 Body。完成本机测试后以用友测试端证据确认实际参数及错误报文。
  2. 验证自定义 `tokenPath`、可选附加标头、SSL 证书错误、禁止转发认证字段到未经批准的地址。
  3. 验证并发取令牌、到期、跨连接隔离、凭据轮换、旧响应迟到、空体 401、重复失效与脱敏错误。
  4. 验证存在有效旧令牌时更新凭据、错账套和超时的探活结果。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test \
    -Dtest="YonbipOpmAuthStrategyTest,YonbipOpmEndToEndTest"
  ```
- **完成标准**：所有首期用例通过，确认 `ApiAuthProviderRegistry` 与 `ConnectorCapabilityService` 暴露 `yonbipOpm`。认证和业务报文经真实测试环境复核，证据在 S4 归档。
