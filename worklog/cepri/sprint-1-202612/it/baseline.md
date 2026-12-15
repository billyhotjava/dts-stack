# 迭代起点 · 2026-12-15

[返回 Sprint](../README.md) · [验收册](README.md)

| 对象 | 可复核事实 | 仍需验证 |
|---|---|---|
| 仓库 | `dts_cepri/main@991c06f37`。环境隔离和 RES 初步改动在工作区，未包含在该提交中 | 冻结实际受测版本，记录改动及评审 |
| 环境 | 前序本地开发环境使用 `dts-cepri-dev`、`dts-cepri-core`，双域名已检查。管理端登录曾验证 | F2/S1/T01 复核业务端登录、项目、密级、受管空目标和独立存储。不得复用 v2.2.5 数据 |
| 入口 | [业务端](https://dts.dev.yuzhicloud.com) 与 [管理端](https://dtsadmin.dev.yuzhicloud.com)，[菜单种子](../../../../source/dts-admin/src/main/resources/config/data/portal-menu-seed.json) | 菜单配置不证明业务角色已有访问权 |
| 接入 | [文件上传服务](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/FileUploadService.java) 和 [原值服务](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/FileSourceRowService.java) 有 RES 改动。`ResFileParser` 已支持 Kahan 补偿均值、显式变量状态与轻量单行回查 `readSourceRow`；平台侧已准备内置标准包 `wind-res-01-standards` 与风电指标模板 | 平台密级代理、提交预检、写入、修订、质量和分析仍待联调与业务验收 |
| 前端 | [文件向导](../../../../source/dts-platform-webapp/src/pages/foundation/access/FileAccessStep.tsx) 与 [预览组件](../../../../source/dts-platform-webapp/src/pages/foundation/access/ResFilePreview.tsx) 已支持结构化状态与中性时长展示。[准入判断](../../../../source/dts-platform-webapp/src/pages/foundation/access/accessManagedFile.ts) 在 F3 落库完成前显式限制 RES 写入 | 仍需完成组件、类型和真实浏览器端到端验证 |
| 测试 | 本机定向单测覆盖 `ResFileParserTest`（25 份全量工作簿比对已收紧至方案容差 `max(1e-9, |预期值| × 1e-10)` 与精确计数/零值比对）、`FileSourceRowServiceTest`、`FileUploadServiceEncryptionTest` 及平台 `StandardPackage*Test` | 仅证明离线解析、加密回查与标准包契约。离线解析未向业务目标导入样例，端到端用例全部待验 |
| 正式交付 | 此次仅编制计划并收口 Review 缺陷 | 未执行正式构建、打包、部署或业务用户验收 |

**已收口的 Review 差异**　原 `ResFileParserTest` 放宽容差已统一收紧至方案标准 `max(1e-9, |预期值| × 1e-10)`；原 `FileSourceRowService.lookup` 回查单行重跑全文件解析问题已重构为轻量 `readSourceRow`；`ResFilePreview` 已去除硬编码样例尺寸警告并支持显式变量状态枚举。后续仍需在 F5/S1~S2 重点解决 `dts-analytics` 默认 2,000 行截断问题。

**本机证据定位**　前序报告位于 `source/dts-ingestion/target/surefire-reports/`，按 ResFileParserTest、FileUploadServiceEncryptionTest、FileSourceRowServiceTest、IngestionJsonResponseSanitizerAdviceTest、FileUploadResourceTest、CsvParseServiceTest、JsonParseAndOdsJsonbWriterTest 核对。该目录为本地临时产物，正式测试时再归档对应版本的脱敏结果。
