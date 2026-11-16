# 离线文件默认替换的原子提交代码（2026-11-16）

归属F2/S6/T01，并复用S2取消、S3原执行恢复。用户当前要求先完成代码、只做基本编译；本记录不表示期次覆盖已完成或业务验收通过。

## 已实现范围

SOURCE_MANAGED、PostgreSQL、_fileLanding.landingMode=create_new的管理文件任务：重复执行复用已有表，不再在装载前drop/create。新增兼容字段仍沿现有结构维护路径处理；已有字段类型不符明确拒绝，不能用隐式重建掩盖结构变化。没有本任务归属快照的已有表、归属未知的旧行拒绝直接采用。

执行准备先读取并冻结已登记数据源、实际数据库、schema/table、PG objectId、结构指纹及一次绑定ID，写入本次execution.targetTables的fileWriteBinding；在创建暂存表、生成运行作业和发布运行意图前持久化。取消或认领改变时不继续发布。没有模型版本的文件目标使用SOURCE_MANAGED绑定，不伪造MODEL_DEPLOYED版本。

Addax仅装载本次暂存表；完整行数、零失败行、原运行状态及新旧尝试顺序满足后，在同一目标事务内删除本任务的旧行并插入新批次，写入暂存表提交标记。APPEND沿用同任务/同文件hash重跑替换规则，文件内部内容相同的行保留。自动生成id由正式目标重新分配，避免暂存id与其他任务冲突。其他任务的行不在删除范围内。

提交和取消观察沿用已有目标锁与原执行回执恢复路径；恢复读取本次冻结绑定，不从当前目标配置推断。已提交回执恢复原执行，不重复加载文件。缺少本次绑定的旧执行不自动认领为新协议；历史补齐保留无法证明的运行身份。

## 明确未完成项

- F2/S6/T01的业务范围/期次、覆盖预览与确认、版本冲突和零行范围头记录仍未实现；本次仅是安全提交前置，Task保持IN_PROGRESS。
- 显式recreate_existing仍沿既有用户确认重建路径，不在本次安全替换范围；非PG的新建文件目标仍沿原路径，不宣称同样事务保证。
- 贴源原值、准确Sheet/原文件行号的S6/T02继续DRAFT。现有row_number/ctid回退不证明真实文件行序，不作为该Task完成证据。
- 清洗表达式、业务坏行和确定去重仍由F3唯一编译器承担。F2不建立平行规则引擎。
- 数据库同水位迟提交/时区、文件范围策略及对应前端入口仍有编码工作。MQ待出现实际队列输入后按真实协议实现；现场联调、QA与交付验收后置，不混入本阶段编译收尾。

## 基本检查和图分析

本批Java21 Maven -Dmaven.test.skip=true compile通过；没有新增或执行测试，没有运行数据库迁移、目标DDL、Airflow/Addax、浏览器或现场验收。没有正式镜像构建、打包、部署。

修改前GitNexus：TargetTableProvisioner LOW（直接上游2）；AtomicModelRefreshService MEDIUM（4）；AddaxJobService MEDIUM（8）；AirflowExecutionSyncService MEDIUM（1）；ModelFileBatch LOW（1）。AtomicModelRefreshPlan为UNKNOWN，已用源码确认Addax、提交服务、同步和DAG调用，不将空流程集合视为无影响。沿已分析的任务服务/取消命令调用边界收窄变更，保留原模型分支。提交前重新索引及scope=all图变化检查，禁止partial/truncated作为通过。

后续进展：本记录所列范围/期次待办已由[同日后续代码](coverage-and-replay-code-20261116.md)补入候选实现；原始行号、清洗衔接及测试仍未完成。保留本记录的历史检查结果，不用其证明后续协议行为。
