# F9/S1/T03：通用业务响应校验与 POST 请求体及 Body 分页游标

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端重构（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与重构内容

消除 H04、H06、H07 中的响应判定、请求体序列化、分页/游标注入与记录提取写死问题：

1. **通用可配置 `responsePolicy`（解决 HTTP 200 假成功，不写死任何厂商字段）**：
   - 在 `ApiSourceContracts` 与 `ApiSourceConfigNormalizer`（支持连接级默认 + 资源级覆盖）新增可选 `responsePolicy`：
     - `successPath`（可选，如 `$.success`）与 `successValues`（可选列表，如 `[true, "true"]`）
     - `codePath`（可选，如 `$.code`）与 `successCodes`（可选列表，如 `["0", "1000000000"]`）
     - `messagePath`（可选，如 `$.message`）
     - `tokenInvalidCodes`（可选列表，命中时视为鉴权失效，触发 `ApiAuthStrategy.invalidateOnAuthFailure` 并重试一次）
   - 在 `ApiHttpEngine.executePage` 解码响应体后、提取记录前执行 `responsePolicy` 校验：不满足条件时抛出带业务码和 `message` 的 `ApiHttpException`，彻底杜绝 HTTP 200 报错被当成空数据页静默结束。
2. **修复 `bodyTemplate` 序列化缺陷与默认 `Content-Type`**：
   - 当 `bodyTemplate` 为 `Map`/`List` 等结构化对象时，通过 Jackson `OBJECT_MAPPER.writeValueAsString(...)` 序列化为规范 JSON（修复原 `String.valueOf(bodyTemplate)` 生成 `{k=v}` 非法 JSON 的 Bug）；为字符串时保持原样，允许显式传 `"{}"`；
   - 若请求含 JSON Body 且未显式指定 `Content-Type`，默认使用 `application/json;charset=UTF-8`（不再硬编码 `application/octet-stream`）。
3. **支持分页与增量游标按 `injectInto` 注入 JSON Body（并在注入后统一交由 `ApiAuthStrategy` 计算签名）**：
   - 扩展 `pagination.injectInto` 与 `cursor.injectInto` 支持 `query`（默认，向后兼容）与 `body`；
   - 当 `injectInto = body` 时，在 `bodyTemplate` 的 JSON 对象副本上按点路径（如 `pageInfo.pageIndex` 或顶层 `pageNum`、`modifiedSince`）合并写入参数并序列化，再触发 `ApiAuthStrategy.prepareRequest`，确保每页动态 Body 的签名正确重算。
   - **重试语义解耦**：将 `requestPolicy.readOnlyQuery`（或 `retryPolicy.retryablePost`）纳入只读 POST 查询重试判断，避免非写接口因不识别 `Idempotency-Key` 而完全无法做 Token 失效恢复或 5xx 退避重试。
4. **对齐 `recordPath` 根数组语义**：
   - 当 `recordPath` 为空或 `"$"` 且响应 JSON 根节点为数组时直接返回根数组元素；根节点非数组且未配置 `recordPath` 时抛出明确 `API_RUNTIME_RESPONSE_PARSE` 提示，消除前后端语义矛盾。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiSourceContracts.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiSourceConfigNormalizer.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiHttpEngine.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/JsonPathLite.java`

---

## 3. 测试方法与验证标准

- **单元测试**（`ApiHttpEngineTest`、`ApiSourceConfigNormalizerTest`、`JsonPathLiteTest`）：
  1. 对应 **S1-TC06**：验证 `responsePolicy` 的 4 种组合（仅 `successPath`、仅 `codePath`、两者组合、命中 `tokenInvalidCodes` 触发刷新重试）；验证未配 `responsePolicy` 时保持原行为。
  2. 对应 **S1-TC08**：验证 `bodyTemplate` 传 `Map`、`List`、JSON String、`null` 时的序列化结果与 `Content-Type`；验证 `pagination.injectInto=body` 含嵌套点路径的多页翻页与空页停止；验证 `cursor.injectInto=body` 注入增量起点与回灌上下界；验证每页 Body 变化后 Strategy 收到的明文 Body 同步变化。
  3. 对应 **S1-TC09**：验证根数组响应在 `recordPath=""`、`null`、`"$"` 下均正确提取，对象响应留空 `recordPath` 时明确报错。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test \
    -Dtest="ApiHttpEngineTest,ApiSourceConfigNormalizerTest,JsonPathLiteTest"
  ```
- **完成标准**：全部新增及回归测试通过，配置归一化 round-trip 不丢失 `responsePolicy` 与 `bodyTemplate`。
