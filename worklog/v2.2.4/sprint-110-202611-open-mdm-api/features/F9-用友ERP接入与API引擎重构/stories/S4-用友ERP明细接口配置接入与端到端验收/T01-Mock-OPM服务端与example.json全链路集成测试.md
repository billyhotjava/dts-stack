# F9/S4/T01：Mock OPM 服务端与 `example.json` 全链路集成测试

归属：[F9](../../README.md) / [S4](README.md) · 类型：集成测试（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与测试内容

在 `dts-ingestion` 测试套件中构建完全模拟用友 YonBIP/NCC OPM 网关的测试服务端（`MockYonbipOpmServer`），并直接读取 `worklog/v2.2.4/s10/req/erp/demo/src/example.json` 作为业务返回体，端到端验证整条采集流水线：

1. **协议级严格校验（防止“假通过”）**：
   - Mock 令牌端点 `/nccloud/opm/accesstoken` 必须真实解密客户端上传的 RSA-OAEP-SHA256 `client_secret`、重算 `SHA1PRNG`+SHA-256 签名并校验 `biz_center`/`grant_type`，校验通过才发放随机 `access_token` 与 `security_key`；
   - Mock 业务端点 `/nccloud/api/pim/bi/queryData` 必须校验 `access_token`、`client_id`、`signature`、`repeat_check`、`ucg_flag`，并支持按配置切换 `L0`～`L4` 报文加解密、返回 `example.json` 全文、以及注入可控故障（HTTP 200 `success=false`、Token 过期、分页响应）。
2. **全链路执行与数据库落库校验**：
   - 通过 `ApiHttpSourceConnector` → `ApiIngestionExecutor` → `ApiHttpEngine` → `ApiRawLandingService` 完整走通；
   - 验证首轮采集后 `ods_api_erp_budget_exec_details` 精确落库 115 行，逐行校验 39 个 JSON 字段与 `example.json` 源数据 100% 一致；
   - 验证修改 1 行/删 1 行/增 1 行后二轮 `replace_snapshot` 采集结果精确一致；
   - 验证模拟业务报错（HTTP 200 + `success=false`）时执行失败且第 1 轮 115 行完整保留；
   - 验证同一连接零代码配置第二个 Mock 资源（如 `/nccloud/api/pim/bi/queryPbs`）独立落库至 `ods_api_erp_pbs`。

---

## 2. 影响范围

- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/MockYonbipOpmServer.java`
- `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/auth/yonbip/YonbipOpmExampleJsonIntegrationTest.java`

---

## 3. 测试方法与验证标准

- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test -Dtest="YonbipOpmExampleJsonIntegrationTest"
  ```
- **完成标准**：覆盖 S4-TC03、S4-TC04、S4-TC05 的全量自动化断言在 PostgreSQL 测试实例下稳定通过，且不依赖外网或远程 ERP 服务。
