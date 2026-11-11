# S10DC-396 验证记录

源码验证：
- Java 21 / Maven 3.9.9，dts-platform + dts-ingestion 的21组定向/扩大回归：289项通过，0失败、0跳过。
- PostgreSQL 17.6 独立 network-none 测试容器，数据库 f2_ods_probe / f2_s10dc396；未写生产数据库。
- 模型列表、批量构建、详情和权限/轮询回归：62项通过。
- TypeScript --noEmit 通过；变更文件 Biome 检查无错误（旧测试有1条 useTemplate 建议）。
- 实际 Addax 6.0.8 验证三种输入，记录见 addax-engine-results.json。引擎先检查字段元数据，因此服务先准备暂存，再启动引擎；提交阶段由 PostgreSQL 服务集成测试覆盖。

既有失败：
IngestionTaskFullRefreshExecutionTest 的6项旧测试中5项在 loadExecutableTask/findByIdForUpdate 查询桩阶段失败。
原始 ba72ca6e9 源码在独立归档测试目录复现相同5项错误，Task ID 为101～105；这组旧用例没有被本单改写。
原始日志：/var/tmp/s10dc-396-3u7wbrf0/baseline-old-execution-tests.log。

影响核对：
ModelDeliveryStatusQueryService/workbenchSummaries、ModelReleaseProgressService/progress、列表单元格、详情、弹窗及其测试已执行 GitNexus 影响分析。
ODS preview 影响6个直接调用，MEDIUM；接入作业生成2个、执行同步2个、启动阶段1个直接调用，LOW。
共享导入链和 Addax 测试被索引标为 CRITICAL，已说明并扩大回归。新符号尚未进入主工作树索引，返回 UNKNOWN；按实际新增调用链复核。
索引刷新完成：192018节点、485452边、1039流程；工具提示部分关系受截断/锁竞争影响，不能把缺失边解释为没有调用。
提交前运行 detect-changes，确认仅本单范围。

正式构建、包校验、浏览器及真实业务环境：
正式构建、包内2630个文件和镜像归档核对通过。构建源码为3f8f1aea40d52dd70b0c547e6e736b1032fa3bac。Chrome95正式静态产物配隔离API夹具的6组断言通过，无页面/控制台错误。未部署，也未声称真实后台页面验收通过。

提交前 detect-changes：55文件、157符号、9流程，risk=high。已核对接入启动、调度登记、执行同步和就绪校准均属本单范围；execute 等部分条目因新增代码后的行号偏移被索引归入变化区间，实际 execute 方法未修改。
三个变更镜像在正式 imgversion.conf 声明为 2.2.4，保留已运行 1.0.0 镜像，不覆盖冻结平台标签。

正式产物浏览器预检发现原 ModelMaterializationStatusCard 未被当前详情向导引用。新增 ModelCurrentProgressCard 并接入 ModelWizardFrame 的实际构建页，使用当前环境、模型修订和刷新时间，等待状态持续轮询；读取失败明确显示需处理。新增入口回归先失败后通过，选定环境与缺失模型隔离均有测试。
详情入口影响分析：1个直接调用入口、1个模块、LOW；索引刷新为192626节点/488223边/1047流程，仍有工具声明的关系截断限制。

最终前端回归74项通过，5项既有跳过；类型检查和新增文件静态检查通过。同步分支后接口边界补验42项通过。浏览器脚本和完整菜单夹具见 browser/，涵盖1366×768和390×844；窄屏表格保持横向滚动。包和镜像证据见 package-verification.json，发布条件见 ../release-report.md。
