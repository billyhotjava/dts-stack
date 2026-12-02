# F4：数据集成可靠性与用友 ERP OPM 引擎收口

> 当前复核状态为 **IN_PROGRESS（`4f6238c41` 二轮复核）**。一轮辅键与包容下界已补齐；二轮复核发现 **GAP-10**（`RealtimeIngestionRunner.java:417-444,488-516` 带主键同水位低主键迟到/更新漏采、无主键同水位 >10,000 行卡死同一批）及 **GAP-31**（`IncrementalSyncService.java:68,158,229` 文件/API 同步策略覆盖边界待确认），真实 ERP 账套（GAP-04）仍待联调。下文保留原交付和验证记录，详见 [二轮复核报告](../../review/20261202-v2-gap-review-4f6238c41.md)。

- **Feature 标识**：`V225-F4`
- **归属**：[Sprint 113](../../README.md) · 分支：`v2.2.5`
- **承接范围**：审校并收口 `v2.2.4/sprint-109/F2`（`S1`、`S10`、`S14`）与 `v2.2.4/sprint-110/F9`（`H06`、`H07`、OPM 凭据 CLI）的真实代码缺口，不做重复重写。

---

## 1. 现状审校与真实缺口处置总览

| 编号 / 主题 | `v2.2.4` 既有基线状态 | 审校发现的真实缺口 | `v2.2.5` 本轮收口实现 |
|---|---|---|---|
| **F9 / H07**（`recordPath` 留空保护） | `ApiHttpEngine.checkResponse()` 在无 `responsePolicy` 且 `recordPath` 留空时直接返回 `List.of()`（静默 0 行） | 响应为 JSON 对象时未报错、静默丢数；存在 `responsePolicy` 且 `recordPath` 留空时报错信息不够明确 | 在非 `probe` 采集路径中检测 JSON 响应：顶层 JSON 数组（或 `recordPath="$"`）正常提取；JSON 对象但未配置 `recordPath` 时显式抛出 `ApiHttpException("API_RUNTIME_RESPONSE_PARSE", ...)` 明确中文诊断信息（保留 `probe` 连通探测与纯文本/HTML 探测兼容、保留 HTTP 200 令牌失效自动重登检测） |
| **F9 / H06**（结构化 `bodyTemplate` 序列化） | `ApiHttpEngine.buildRequest()` 已对 `Map`/`List` 使用 `OBJECT_MAPPER.writeValueAsBytes` 并默认设置 `application/json` | 缺少针对多字段 `Map`（如 `{"dept":"D01","page":1}`）与 `List` 序列化为合法 JSON、绝不退化为 Java `Map.toString()`（`{dept=D01, page=1}`）的显式单测 | 在 `ApiHttpEngineTest` 新增 `postSerializesMultiFieldMapAndListBodyTemplateAsValidJsonNeverJavaToString` 等单测，固化结构化序列化与签名原文保真行为 |
| **F9 / OPM 凭据工具 CLI** | 仓库已具备 `tools/yonbip-opm/OpmCredential.java`（及打包脚本预编译 `OpmCredential.jar`）与 `OpmCredentialToolTest` | `bin/` 下缺少统一运维包装入口脚本，直接调用较繁琐且缺少命令行密钥参数防泄露拦截 | 新增可执行脚本 `bin/dts-opm-credential.sh`：拒绝 `--app-secret` / `--client-secret` / `--secret` / `-s` 命令行传参，校验 Java 21+，优先以 `exec` 调用 `OpmCredential.jar`、开发环境回退 `OpmCredential.java`，密钥仅经无回显终端或 stdin 读取 |
| **F2 / S14 原则 3**（禁止新设/改绑 `modelTarget`） | 后端 `IngestionTaskService.create/updateInternal` 已拦截新建或新增/修改 `modelTarget`，前端 `accessPlanPayload.ts` 已移除写入 `modelTarget` 并保留历史只读兼容 | ① 前端 `useAccessPlanWizard.ts` 的 `PASSTHROUGH_SAFE_ERROR_CODES` 遗漏 `INGESTION_MODEL_TARGET_DEPRECATED`，导致后端报错被通用文案吞掉；② `IngestionTaskServiceTest` 未覆盖编辑态"新增绑定 / 改绑其他模型 / 保留存量未改绑定"三种分支 | ① 在 `useAccessPlanWizard.ts` 补齐 `INGESTION_MODEL_TARGET_DEPRECATED` 白名单透传及对应前端单测；② 在 `IngestionTaskServiceTest` 补齐上述 3 个分支单测验证 |
| **F2 / S1**（增量水位边界去重与时区规范） | `IncrementalSyncService`、`IncrementalReplayPolicy`、`IncrementalWatermarkSql` 已落地，但 2026-11-16 仅基本编译、缺少独立单测 | ① `IncrementalReplayPolicy.lower()` 未兼容 `+08` 短偏移、`Asia/Shanghai` 转换、空格分隔或纯日期串，会抛 `DateTimeParseException`；② `updateCheckpointOnSuccess()` 在回看窗口 `MAX < checkpoint` 或等值不同偏移（`+08:00` vs `Z`）时未做单调非回退语义比较；③ 缺少统一边界谓词与确定性辅键（tie-breaker）辅助方法及完整单测 | ① 在 `IncrementalWatermarkSql` 补齐 `normalizeWatermark`、`shiftSeconds`、`compareWatermarks`、`buildLowerBoundPredicate`（支持 `>=` 边界包含与 `(col > W OR (col = W AND tieCol > T))` 辅键去重、ISO-8601 UTC/`Asia/Shanghai` 规范化）；② 修复 `IncrementalReplayPolicy.lower()` 与 `IncrementalSyncService`（`timestamptz` 规范化 + 单调非回退推进）；③ 新增 `IncrementalWatermarkTest` 与 `IncrementalSyncServiceTest` 回归用例 |
| **F2 / S10**（运行临时文件与执行产物留存清理） | 已有 `IngestionRuntimeArtifactService` 覆盖单执行 `runtime_artifacts` 清单的单条预览/清理及默认关闭轮询 | ① 缺少统一可配置 `dts.ingestion.retention.days`（默认 30 天）留存清理服务；② 缺少上传目录过期孤儿临时文件回收（严禁删除活动/运行中任务及未删除任务引用文件）；③ 缺少管理员批量触发接口 `POST /api/ingestion/maintenance/cleanup-expired-artifacts`（含 `dryRun`） | 新增 `IngestionRunArtifactRetentionService` 与 `IngestionMaintenanceResource`（`ADMIN` / `OP_ADMIN` 权限，支持 `dryRun` 默认 `true` 与 `retentionDays` 覆盖），组合委托 `IngestionRuntimeArtifactService` 回收终态过期执行产物并安全回收无引用的过期上传文件（拒绝软链接与越界路径、保护全部未删除任务与活动执行引用文件），并在 `application.yml` 增加 `dts.ingestion.retention.*` 配置与 `IngestionRunArtifactRetentionServiceTest` 单测 |

---

## 2. 本轮变更文件清单

- **CLI 包装脚本**
  - `bin/dts-opm-credential.sh`（新增，`chmod +x`）
- **后端（`source/dts-ingestion/`）**
  - `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiHttpEngine.java`
  - `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalWatermarkSql.java`
  - `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalReplayPolicy.java`
  - `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalSyncService.java`
  - `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IngestionRunArtifactRetentionService.java`（新增）
  - `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/web/rest/IngestionMaintenanceResource.java`（新增）
  - `source/dts-ingestion/src/main/resources/application.yml`
  - `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/api/ApiHttpEngineTest.java`
  - `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/IngestionTaskServiceTest.java`
  - `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/IncrementalSyncServiceTest.java`
  - `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/IncrementalWatermarkTest.java`（新增）
  - `source/dts-ingestion/src/test/java/com/yuzhi/dts/ingestion/service/etl/IngestionRunArtifactRetentionServiceTest.java`（新增）
- **前端（`source/dts-platform-webapp/src/pages/foundation/`）**
  - `source/dts-platform-webapp/src/pages/foundation/access/useAccessPlanWizard.ts`
  - `source/dts-platform-webapp/src/pages/foundation/access/useAccessPlanWizard.test.ts`

---

## 3. 分阶段验证记录

### 阶段 1：源码与本机测试（PASS）

1. **OPM CLI 语法与端到端冒烟验证**
   - `bash -n bin/dts-opm-credential.sh`：通过。
   - 合成 2048 位 RSA 公钥 + stdin 管道实测：成功输出 `client_secret={{secrets.password}}` 与默认请求头 JSON，输出不含明文密钥；传入 `--client-secret` 参数时以退出码 `2` 显式拒绝。
2. **后端 `dts-ingestion` Feature 级单元与 PostgreSQL Testcontainers 集成测试（`TESTCONTAINERS_RYUK_DISABLED=true`）**
   - 命令：`TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-ingestion/pom.xml -B test -Dtest="ApiHttpEngineTest,ApiRawLandingServiceTest,ApiOpmExampleJsonIT,OpmCredentialToolTest,ManagedFile*Test,SharedDatabaseFullRefreshTest,OdsTemplateAlignmentServiceTest,IngestionTaskServiceTest,IncrementalSyncServiceTest,*Retention*Test,*Watermark*Test,ApiConnectorContractResourceTest,ApiIngestionExecutorTest,IngestionRuntimeArtifactServiceTest,ServiceDependencyAuthenticationFilterTest"`
   - 总结果：**283/283 通过（0 Failures, 0 Errors, 0 Skipped）**，分项：
     - `ApiHttpEngineTest`：61/61
     - `ApiRawLandingServiceTest`：12/12（Testcontainers PostgreSQL 17.6）
     - `ApiOpmExampleJsonIT`：6/6（Testcontainers PostgreSQL 17.6 + 模拟 OPM 服务端）
     - `OpmCredentialToolTest`：2/2
     - `ApiIngestionExecutorTest`：11/11
     - `ApiConnectorContractResourceTest`：16/16
     - `IngestionTaskServiceTest`：111/111
     - `IncrementalSyncServiceTest`：23/23
     - `IncrementalWatermarkTest`：5/5
     - `IngestionRunArtifactRetentionServiceTest`：3/3
     - `IngestionRuntimeArtifactServiceTest`：5/5
     - `ManagedFileLandingGuardTest`：5/5
     - `SharedDatabaseFullRefreshTest`：3/3
     - `OdsTemplateAlignmentServiceTest`：6/6
     - `ServiceDependencyAuthenticationFilterTest`：14/14
3. **前端类型检查与组件/契约测试**
   - `corepack pnpm@10.28.0 --dir source/dts-platform-webapp exec tsc --noEmit`：通过（0 errors）。
   - 定向 Vitest（`useAccessPlanWizard.test.ts`、`accessPlanPayload.test.ts`、`ModelTargetBindingPicker.test.tsx`、`accessTargetSummary.test.ts`）：**4/4 文件、82/82 测试通过**。
   - `node --test` 源码契约测试（`FileAccessStep`、`DatabaseAccessStep`、`AccessWorkspace`、`AccessPlanDetailPage`）：**29/29 通过**。
   - 全量目录运行说明：`vitest run src/pages/foundation/` 中另有 21 个使用 `node:test` 运行的 `*.source-contract.test.ts` / helper 测试文件非 Vitest 格式，以及 1 项与本轮改动无关的既有基线断言差异（`AccessPlanSteps.test.tsx:202` 仍断言旧文件类型提示文案，实际组件已扩展支持 JSON/JSONL/NDJSON/LOG/TXT）。

### 阶段 2～4：正式构建、容器部署与真实页面验收（NOT_RUN）

- **阶段 2（鲲鹏 ARM64 正式构建与交付包）**：`NOT_RUN`（待二轮整改提交并推送后在旧鲲鹏 `116.204.25.38` 按 `imgversion.conf` 执行）。
- **阶段 3（容器部署）**：`NOT_RUN`（部署前须经用户确认）。
- **阶段 4（真实页面与用友 ERP 真实测试账套联调验收）**：`NOT_RUN`。

## 剩余工作与验收

- **GAP-10 实时微批断点修复（联动 `F1/S2/T04`，Wave R2-2）**：带主键场景改用回看窗口 `inc >= W - lookback` 配合已有 `ConflictMode.DO_UPDATE` 幂等 Upsert，消除同水位低主键迟到/更新漏采；无主键场景在 `configJson` 增加同水位确定性分页排空（或 PG `ctid` 分片），并在不支持排序且单水位超 `MAX_BATCH_SIZE(10,000)` 时显式转 `ERROR` 阻断死循环。
- **GAP-31 多源策略口径与 GAP-04 真实账套联调**：在 `ConnectorCapabilityService` 明确声明 `JDBC/API/FILE` 对全量/增量更新/增量追加的支持矩阵；对有更新语义的 JDBC 增量引导使用 `bounded_replay`；获取甲方真实用友 ERP 账套完成 OPM 联调与 ODS 对账。 [Sprint 113 补齐计划](../../remaining-work.md#3-f2f6-核心能力剩余清单)
