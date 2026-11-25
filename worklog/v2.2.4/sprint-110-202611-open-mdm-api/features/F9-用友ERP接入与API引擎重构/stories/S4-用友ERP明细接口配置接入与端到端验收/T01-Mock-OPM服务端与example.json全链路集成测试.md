# F9/S4/T01：模拟 OPM 服务端与采购明细样本集成测试

归属：[F9](../../README.md) / [S4](README.md) · 类型：集成测试（`dts-ingestion`） · 状态：**DRAFT**

## 1. 输入

- **协议依据**：[SDK 核对记录](../../assets/opm-sdk-check/README.md)。模拟服务端的校验逻辑沿用其中 `OpmViaJwtLoginCheck.java`。
- **配置**：按 [S2/T02 配置说明](../S2-OPM配置方式与凭据工具/T02-OPM连接配置说明与引擎验证.md) 配置，固定值由 S2/T01 小工具生成。
- **样本**：由 `example.json` 按 S2/T03 规则脱敏派生，保留 115 行、每行 39 字段、空值分布、金额精度、中文和一对多关系，另加 1 行与已有记录完全相同的重复行（共 116 行）。存放于 `source/dts-ingestion/src/test/resources/` 下，不使用原始文件。
- **凭据与地址**：只用合成凭据和本机地址。业务和令牌实测使用获准的测试地址与端口。分别验证有效私网配置及默认拒绝、同 IP 另一个主机、跨来源和环回拒绝。

测试设计可与 T02 的联调准备并行；正式运行依赖 S1、S2/T01 完成，以及 PostgreSQL 测试库可用。

## 2. 测试内容

1. **模拟服务端**（JDK `HttpServer`）独立校验请求：
   - 令牌请求：参数个数、空请求体、用测试私钥解密 `client_secret`、独立计算签名。
   - 业务请求：请求头、签名对应实际请求体。
   - 任一项不符时，按 OPM 格式返回 `success=false`，确保实现错误会暴露出来，而不是被宽松的模拟服务端放过。
2. **实际执行与核对**：
   - 走真实执行路径：`ApiHttpSourceConnector` → `ApiIngestionExecutor` → `ApiHttpEngine` → `ApiRawLandingService` → 目标表。
   - 首轮核对：`_dts_raw_record` 与样本逐行比对内容和出现次数。
     - 追加方式：按“资源 + 内容哈希”去重，重复行只保留 1 行，共 115 行。这是现有行为；用友补充主键后，不同记录不会内容完全相同。
     - 首期快照：重复行保留，共 116 行。
3. **第二轮与失败**：
   - 第二轮样本改 1 行、删 1 行、增 1 行。若验证追加路径，删除用对应键的 `dr=1` 记录明确表达，并核对已验收的当前视图。
     - 追加方式下，核对目标表新增的行；再用“按主键取最新”的查询核对结果与第二轮源数据一致。只有用友提供主键时才能做这一步，模拟样本中补上合成主键、`ts`、`dr`。
     - 首期快照替换后，目标表与第二轮源数据完全一致。
   - 依次模拟以下失败，每次执行都记为失败，目标表不新增不完整的数据：
     - `success=false` 且 `data=null`；
     - 令牌失效后重取仍失败；
     - 响应中途断开。
   - 另外模拟 HTTP 200 携带业务失败但记录数组为空或非空、总数缺失或与实际行数不符、未获准的空成功结果。均须失败并逐内容和次数核对上一成功快照。显式允许后，只有成功、总数为零且空数组才允许清空。
4. **令牌**：
   - 两次执行之间令牌未过期时，只取一次令牌。
   - 模拟服务端返回 401 后，重新取一次令牌即恢复。
   - 按 `expiresInPath` 配置的有效期到期后，重新取令牌。
5. **第二资源**：同一连接在另一任务配置第二个模拟资源（不同资源路径和记录路径，使用相同的签名请求体），独立落表。

## 3. 执行与完成标准

集成用例按 dts-ingestion 现有 Failsafe 约定命名为 `ApiOpmExampleJsonIT`，在本机独立测试库运行：

```bash
mvn -f source/pom.xml -pl dts-ingestion -am verify
```

归档测试数、关键断言和受测提交。用例必须实际运行并通过；被跳过的用例登记为待执行。真实用友和现场页面的结果由 T02 独立记录。

## 4. 本机验证记录（2026-11-25）

- 基线提交 `575351570`（含 `8797708a3`）+ 本机补齐测试，JDK 21.0.13 下执行：
  - `dts-ingestion` API 定向单元与 PG 落库测试 **96 项全部通过**（`ApiPropertiesTest` 3、`ApiHttpEngineTest` 48、`ApiHttpSourceConnectorTest` 10、`ApiRawLandingServiceTest` 12、`ApiConnectorContractResourceTest` 12、`ApiAuthProviderRegistryTest` 5、`OpmCredentialToolTest` 1、`CursorTrackerTest` 4、`JsonPathLiteTest` 1）。
  - `ApiOpmExampleJsonIT` **4 项集成用例全部通过**（隔离 PostgreSQL 17.6 Testcontainers）：
    1. 使用由 `example.json` 按 S2/T03 规则确定性脱敏派生的样本文件 `source/dts-ingestion/src/test/resources/fixtures/yonbip-opm-budget-exec-sanitized.json`（115 行 × 39 字段保留原空值分布、基数、中文与金额精度，另加 1 条完全重复行共 116 行，零敏感原文泄露），经真实子进程 `tools/yonbip-opm/OpmCredential.java` 生成配置，由严格模拟服务端真实 RSA-OAEP-SHA256 解密与独立 SHA-256 验签，完成两轮快照替换与多项失败/独占回滚校验。
    2. `midStreamDisconnectPreservesPreviousSnapshot`：模拟 200 响应传输中途断连，核对失败回滚并完整保留上一成功批次 116 行。
    3. `token401RefreshRetryFailureAndExpiryRefreshWorkEndToEnd`：验证令牌复用、401 重登恢复、重登失败保留旧快照，以及按 `expiresInPath` 到期主动刷新。
    4. `secondResourceOnSameManagedConnectionLandsIndependently`（S4-TC05）：同一托管连接在另一任务配置第二个资源路径与记录路径，共享缓存令牌并独立落表。
- 非环回私网准入（`allowNonGlobalTargetsForTests=false` + `private-targets`）由 `ApiHttpEngineTest`、`ApiConnectorContractResourceTest` 与 `OpmViaJwtLoginCheck`（9/9 通过）在本机覆盖；真实用友配置、84.99 ARM64 正式构建部署及现场四阶段验收留待 T02 独立留证。
