# F4-T01：服务端包暂存与 runId 贯穿

**状态**：DONE（代码；“请求体 <10KB”未满足，过期清理沿用现有机制，见交接）；应用、Excel、差异查询待各自 Task 接入）；**类型**：开发；**优先级**：P0；**估算**：M
**负责人**：建模后端 + 前端，人员待定
**依赖**：F0-T01；**消费方**：T02、F2-T03、F5

## 目标

上传后包和转换结果保存在服务端，后续步骤只传 runId，消除整包 JSON 在浏览器和服务端之间的往返（B4）。

## 工作内容

1. 暂存：上传的原始 ZIP（按校验和去重）和转换后的 `ModelPackage` 存放在受控目录或数据库大字段（评审选型，沿用现有预览暂存 `ModelSpecImportPreviewRepository` 的配额机制），与 runId 和 `inspectionProof` 绑定。
2. 接口：预览、应用、Excel 导出与回填、差异查询均改为按 runId 读取；保留旧请求格式一个版本（兼容旧前端），通过 facade 统计调用量后删除（与 S105 A9 一致）。
3. 配额与清理：单规划、单租户暂存总量与活动运行数沿用现有配额并配置化（T04）；过期（默认 7 天，配置项）且未应用的运行自动清理；已应用运行只保留包校验和、摘要和审计，原始包按保留策略清理。
4. 安全：暂存文件不对外提供下载链接；读取时校验租户和规划归属。

## 完成标准（DoD）

- [ ] 2,000 个模型包：预览请求体 < 10KB。
- [ ] 过期运行被清理，配额释放；已应用运行的审计可查。

## 实际结果

2026-10-18 切片 2（分支 `feat/s106-package-staging`）：

- 选型：暂存在数据库表 `modeling_model_spec_import_staged_package`（变更集 `20261018_01_model_import_staged_package`，前向建表，可回滚删表），按租户 + 检查人隔离，过期时间等于 inspection proof（30 分钟）；每人保留最近 `staged-packages-per-actor`（默认 5）个，过期行由现有 `ModelSpecImportPreviewPayloadCleanup` 定时删除。
- inspect 返回 `stagedPackageId`；预览请求可只带 `stagedPackageId`（不得同时带 `package`），服务端读出可信包后**仍按 inspection proof 校验**，未新增信任路径。旧的回传整包请求保持兼容（限额不变）。
- 暂存引用请求的解析限额：`selectedUniqueIds`、`semanticOverrides`、`domainMappings`/`sourceMappings` 上限 5,000；流式预算 40 万 token（16MiB 请求体上限不变）。其他数组仍受 500 的上限。
- 新增配置 `package-bytes`（转换后模型包上限，默认 16MiB，硬上限 256MiB），inspect 与预览服务共用。
- 前端：`previewPackageReference` 有暂存 id 时只发送 id。
- 降级：inspect 时暂存失败（如变更集未执行）不影响检查，只记 WARN、不返回 `stagedPackageId`，前端自动回退为回传整包。
- **仍未解决**：应用一次最多 200 个（F4-T03）；预览仍为同步请求（F4-T02）；inspect 响应仍把整包返回浏览器用于页面展示（F4-T04 前端大列表时改为分页）。
- 源码/测试：后端 310 项中 309 项通过；`ModelSpecImportStagedPackageRepositoryIT` 因本机 Testcontainers 1.20.6 无法连接 Docker 29（最低 API 1.40）未能执行，改为在一次性 PostgreSQL 18.4 容器中直接执行变更集 DDL 与仓库 SQL：建表、按人隔离、裁剪、过期删除与 3 类非法行约束均符合预期。前端 `tsc --noEmit` 通过；逆向建模相关 vitest：`prototypeReplacement.source-contract.test.ts` 2 项在基线代码上同样失败、与本改动无关。**更正（切片 3 时发现）**：本切片新增的 `modelSpecImportApi.staging.test.ts` 当时因缺少 jsdom 环境未能加载（文件级失败，被误计为基线问题），切片 3 补 `@vitest-environment jsdom` 后通过。
- 流程说明：本切片的 GitNexus 影响分析在改动后补做（应在改动前）；符号级无 HIGH/CRITICAL（`ModelPackageValidator` MEDIUM，其余 LOW 或经文本检索确认）。`detect-changes` 评为 **HIGH**（12 条流程），全部是 `ReverseModelingPage` 组件流程：组件内只改了预览请求体一行，但工具把整页流程计为受影响；真实页面预览路径须在部署后验收。补测：降级 1 项、资源/解析/暂存相关测试 39 项全部通过。
- 正式构建/交付包、容器部署、真实页面：NOT_RUN。

## 交接：剩余工作（2026-10-19）

- **现状**：检查后包暂存在 `modeling_model_spec_import_staged_package`，预览请求只带 `stagedPackageId` 与选择、覆盖等设置；暂存失败时前端回退为回传整包（受 200 个模型等旧上限约束）。应用请求只带 id；应用与 SQL 对比读取预览运行中冻结的计划与载荷。
- **与 DoD 的差距**：2,000 个模型时选择列表约 80KB，未达到“<10KB”。如需满足，可让预览请求以“全选可导入模型 + 排除列表”表达选择，服务端展开；属于接口变更，需同步 `ModelSpecImportPreviewRequestParser` 的上限与前端。
- **清理**：暂存包随检查证明过期；预览运行按 `PREVIEW_TTL` 过期并清理载荷（`payload_redacted_at`），应用结果与审计保留。工作内容第 3 条的“默认 7 天、可配置”未单独实现，如需要再加配置项。

## 2026-10-19 续写（待统一验证）

新预览提交先冻结确认配置，再传配置 id/hash；请求与选择规模脱钩。保留窗口配置 DTS_MODEL_IMPORT_RETENTION，默认 P7D，有界 5 分钟至 7 天。旧小包接口保持兼容。源码待统一验证。
