# 迭代起点 · 2026-12-15

[返回 Sprint](../README.md) · [验收册](README.md)

| 对象 | 可复核事实 | 仍需验证 |
|---|---|---|
| 仓库 | `dts_cepri/main@991c06f37`。环境隔离和 RES 初步改动在工作区，未包含在该提交中 | 冻结实际受测版本，记录改动及评审 |
| 环境 | 前序本地开发环境使用 `dts-cepri-dev`、`dts-cepri-core`，双域名已检查。管理端登录曾验证 | F2/S1/T01 复核业务端登录、项目、密级、受管空目标和独立存储。不得复用 v2.2.5 数据 |
| 入口 | [业务端](https://dts.dev.yuzhicloud.com) 与 [管理端](https://dtsadmin.dev.yuzhicloud.com)，[菜单种子](../../../../source/dts-admin/src/main/resources/config/data/portal-menu-seed.json) | 菜单配置不证明业务角色已有访问权 |
| 接入 | [文件上传服务](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/FileUploadService.java) 和 [原值服务](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/FileSourceRowService.java) 有 RES 改动。工作区另有 ResFileParser 及候选映射 res-01.tsv | 平台密级代理、提交预检、写入、修订、质量和分析没有联合验收 |
| 前端 | [文件向导](../../../../source/dts-platform-webapp/src/pages/foundation/access/FileAccessStep.tsx) 与预览草稿已改动。[准入判断](../../../../source/dts-platform-webapp/src/pages/foundation/access/accessManagedFile.ts) 暂时限制 RES 写入 | 前一轮构建记录不完整。重新执行类型、组件和浏览器测试后才能判断是否可用 |
| 测试 | 前序本机 Surefire 报告中 7 个定向测试类共 49 项通过，含解析器离线比对工作簿 | 这只证明相应测试路径。离线解析未向业务目标导入样例，端到端用例全部待验 |
| 正式交付 | 此次仅编制计划 | 未执行正式构建、打包、部署或业务用户验收 |

**需复核的差异**　现有 ResFileParserTest 采用 `1e-9 × max(1, |预期值|)`，大数值时比方案建议的容差宽。F2/S2/T01 与 F5/S1/T03 需要按[验收册](README.md)统一后重验。当前离线结果不能替代正式的逐列对账。

**本机证据定位**　前序报告位于 `source/dts-ingestion/target/surefire-reports/`，按 ResFileParserTest、FileUploadServiceEncryptionTest、FileSourceRowServiceTest、IngestionJsonResponseSanitizerAdviceTest、FileUploadResourceTest、CsvParseServiceTest、JsonParseAndOdsJsonbWriterTest 核对。该目录为本地临时产物，正式测试时再归档对应版本的脱敏结果。
