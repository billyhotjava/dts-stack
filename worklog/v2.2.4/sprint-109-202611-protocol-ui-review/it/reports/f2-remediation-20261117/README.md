# F2 首轮真实测试缺陷修复

日期：2026-11-17。依据：[首轮真实验证报告](../f2-f3-browser-20261117/README.md)。本记录只说明修复与开发验证，不改写原报告的失败事实，也不把源码测试通过当成52条产品用例验收通过。

本机基线 `32da5d5d580bcc9b9a2a02abeb16a8289e13c82f`，分支 `v2.2.4`。修复源码提交为 `f59b361b38b4512edaf3b63a546c6863561e274e`；后续文档归档提交不改变受测生产源码。其他会话的50个未提交文件已记录摘要并保持原样；没有包含其业务修改。

## 修复范围

| 原问题 | 本次行为 | 对应验证 |
| --- | --- | --- |
| QA-01：编辑增量任务丢失回看策略、主键、范围和源时区 | 编辑保存直接复用向导已验证的增量策略，保留UTC/真实主键/回看范围/源条件确认；回到全量时移除增量配置。再次编辑仍要求重新确认源条件 | 三条前端回归先失败后通过；真实PG回看、上界冻结与迟提交对账 |
| QA-02：文件结构指纹查询 `text || "char"` 报错 | 将PG身份列/生成列标记显式转为text；仍校验目标物理对象和结构，结构变化继续拒绝 | PG17真实表含identity/generated列，绑定稳定；ALTER后拒绝旧绑定 |
| QA-03：准备失败反复进入“仅失败表重试” | JDBC/文件尚未取得Airflow执行身份时不安排该自动重试；清除此前已安排的无效重试，不创建子执行。不自动扩大成整批重跑。API的资源原子重试、已派发任务的暂时性故障重试保留 | 调度/领取/已接受子执行单测；PG真实JPQL核对准备失败、已派发失败及API失败；SQL操作符错误归为不可自动重试的DDL错误 |
| QA-04：公开facts/history-sync入口404 | 平台补齐两个GET代理，先检查任务读取权限，再读取接入服务本地事实；转发environment，保留上游HTTP错误、既有脱敏和失败语义；不调用执行/历史同步/运维登记 | 客户端协议、MockMvc跨任务拒绝、503失败传播、不发生写入/外部同步 |
| QA-06：公式预览显示文本而执行读取缓存 | 上传预览读取已保存的公式缓存，类型推断使用缓存类型，不重新求值；XLSX缺少结果或缓存错误明确拒绝。原入口补充计算、保存、重新上传说明 | 缓存35而公式计算值30的样本仍预览35；无缓存样本明确失败 |

旧版本已经丢失的增量策略无法从现有配置还原，不能猜测主键或自动放大回看范围。受影响任务升级后需重新编辑、确认策略并准入；历史严格水位配置与旧执行快照没有被批量重写。

本轮未修改F3模型工作台“业务定义”切换问题QA-05；未实现MQ/JSON文件/日志。API私网地址治理仍保留，没有为测试放开网络或绕过URL限制。

## 开发验证

结果详见 [local-validation.json](local-validation.json)，原始日志在 [evidence](evidence/)。

- 后端10组 **136项通过、0失败、0错误、0跳过**，包含真实PG的8项。数据库增量用两个真实连接验证：首轮3行37，迟提交后4行42，再次回看仍4行42；冻结后插入的新水位记录在下一轮进入，最终5行47。写入策略参数同时核对为 `update(id)`。这属于组件/数据库集成验证，没有宣称执行了Airflow/Addax正式容器。
- 前端2组 **45项通过**；新增的三条编辑配置测试在修复前均失败、原有29项通过，修复后全通过。
- `pnpm build`通过类型检查及既有Chrome95兼容构建；27个产物CSS无原始 `@layer`；三个改动前端文件Biome通过。本轮尚未对新部署开展Chrome95/桌面/窄屏真实页面验收。
- 平台常规Maven测试在**其他会话已修改的** `ModelingBuildReviewRegressionTest.java:75` 测试编译阶段失败，类型为Strategy不能传入String；没有修改、排除或覆盖该源码。生产代码已编译，通过Maven取得测试依赖，单独javac编译本轮两组平台测试后用Surefire运行，48+36项通过。不能据此声称平台完整测试编译已通过。
- 新增测试使用本机已有隔离PG测试容器，创建独立 `f2_qa_report_*` 数据库；每次结束均删除本次数据库。没有连接84.99业务库执行单测，也未修改既有业务数据。

主要命令：

```bash
mvn -f source/pom.xml -pl dts-ingestion -am -Dtest=IngestionRetryServiceTest,ExecutionFailureClassifierTest,FileUploadServiceEncryptionTest -Dsurefire.failIfNoSpecifiedTests=false test
mvn -f source/pom.xml -pl dts-ingestion -am -Dtest=IngestionRetryServiceTest,IngestionFactsServiceTest,IngestionHistorySyncResourceTest,ManagedExcelRowPlanTest -Dsurefire.failIfNoSpecifiedTests=false test
# DTS_F2_PG_URL / USER / PASSWORD 仅为本机隔离测试数据库；必须实际提供，不能把条件跳过当作通过。
mvn -f source/pom.xml -pl dts-ingestion -am -Dtest=ManagedFileTargetBindingPostgresIT,IncrementalReadSnapshotPostgresIT -Dsurefire.failIfNoSpecifiedTests=false test
# 平台完整测试编译的阻断和聚焦运行方式见日志；未更改Maven测试排除规则。
cd source/dts-platform-webapp
pnpm exec vitest run src/pages/foundation/access/accessPlanPayload.test.ts src/pages/foundation/access/AccessPlanSteps.test.tsx --maxWorkers=2
pnpm build
```

## 影响分析与交付边界

GitNexus已重新索引到本机基线，逐符号分析见 [预编辑摘要](evidence/pre-edit-impact-summary.json)。增量更新函数、错误分类和服务客户端为HIGH，已在修改前告知并扩展相关回归。Spring控制器的UNKNOWN通过HTTP映射、实际前端调用和权限测试核对，不作为“没有调用者”的证据。全工作区图分析包含其他会话代码，风险CRITICAL，见 [变更摘要](evidence/graph-change-summary.json)；不据此宣称全仓代码审查通过。

代码与本机开发测试已完成。三个正式ARM64镜像和升级包已完成并核验，见 [正式交付记录](arm64-delivery.md)。部署和新版本真实页面复验仍未执行。升级后须用新任务复验QA-01～04/06，再继续原52条受阻和未执行场景；历史任务61已存在重复数据，本轮没有擅自修正其数据或推进检查点。

暂存区图分析：本轮30个文件、49个索引符号，风险LOW，无partial/truncated标记；不以未列出执行流程作为“没有运行影响”的证明。源代码及新写MD/JSON差异格式检查通过；原始编译/测试日志保留工具输出的空白。

补充的本机界面兼容验证见 [记录](evidence/ui-result.json)：Chrome156及真实Chromium95.0.4638.0，在1366与390宽度均显示文件向导和公式策略，无脚本错误。使用已构建前端和合成只读API，账号未授予上传密级，上传保持禁用；不代表真实登录、文件提交或完整页面验收通过。
