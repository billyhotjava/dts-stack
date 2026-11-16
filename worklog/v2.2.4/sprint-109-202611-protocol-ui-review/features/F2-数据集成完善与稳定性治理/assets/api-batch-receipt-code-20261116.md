# API原批次回执与取消收尾代码（2026-11-16）

归属F2/S7/T01～T02及S2/T02；沿用S3原执行恢复原则。本轮用户要求先编码、仅基本编译，未新增或执行测试。原S3数据库切片的历史结果不能证明新增API链通过。

## 提交事实

新原生API执行认领时写入apiCommitReceiptVersion=1及准备认领ID，连同原修订、配置校验和、原批次和原执行传给工作线程。新运行在第一条HTTP采集前取得目标PG会话advisory lease，整个抓取、临时落库及清理期间保留；等待HTTP不保持目标写入事务。原始JSON、游标和独立技术元数据仍沿已有贴源落库契约，不增加业务清洗/表达式引擎。

正式发布在同一目标事务内插入原值、更新游标、保存dts_api_ingestion_batch_receipt（原task/execution/batch/config checksum、读写计数、资源统计和原源/目标引用），随后commit。源/目标引用在commit前从本次原计划和实际计数生成；回执恢复不再请求业务提供方API或借当前编辑配置补旧引用。端点统计沿既有处理去除query/userinfo/fragment，不保存请求凭据或响应body。

平台元数据提交失败、commit结果不确定、正式发布rollback未确认时保留running/cancel_requested，占用不提前解除，nextRetryAt清空，标记API_COMMIT_PENDING。详情显示核对提示，不盲目发起新采集。目标回执证明成功后只恢复原执行计数/引用、提交元数据和既有后续处理意图；质量、血缘/登记仍由独立流程处理。较旧执行不覆盖任务最新运行摘要。

恢复以原标识校验和为准，不重抓HTTP页面。目标会话lease未取得、数据库不可用、回执归属/身份异常均保持未知；取得lease后重置读事务快照，再读取回执，避免REPEATABLE_READ下用取得lease前的旧快照误判无提交。原批次没有提交且原执行已标记待确认，才完成失败收尾，不新增自动数据重试；普通仍运行且无回执的任务不会仅凭一次无记录被强制结束。

## 取消

新协议原生API取消保留持久取消请求，由原生路径处理，不交给Airflow文件停止协议。生产工作线程在取得目标lease后、逐页写入前、正式提交前读取原执行状态；取消/已取消禁止继续发布。取消早于认领时沿准备认领规则完成未启动取消。

恢复器只有在拿到原目标会话lease且确认无提交后，才把cancel_requested完成为cancelled。尚未取得lease的迟到线程仍需读取持久取消状态，不能在取消完成后开始HTTP/目标写入。已进入commit则按实际回执恢复success，不宣称取消可以撤销已提交数据。清理连接失败不将已确认提交改为失败；未确认结果保留占用供后续核对。

原生恢复使用独立单线程ingestionApiRecoveryScheduler，每轮最多20条、默认轮间15秒，冻结ID上界并按ID轮转，单条观察失败不回滚或饿死其他执行。目标表和游标只读观察；无HTTP采集重放。

## 存量、归属和资源

没有apiCommitReceiptVersion=1的历史API运行不承担新协议的回执义务；缺回执不能当作未提交。此类运行记录保留未知并记录协议不可用，不能整体自动认领/迁移。新协议若缺原修订/校验和明确拒绝恢复，不改用当前任务配置。

目标恢复表属于F2运行协议，以固定归属comment核对，和业务模型表分离；已有同名非协议表拒绝使用。首次创建受短DDL锁协调，通常发布不使用全局DDL锁。模型表本身仍由F3维护。目标角色须能创建该平台运行结构，或由DBA预先按同一受控结构配置；权限不足时发布前失败并保留原数据。不能随意删除回执表/记录，它们是未决执行的对账依据。

11迁移仅给元数据库增加活动原生API恢复的部分索引（并发创建）；目标运行表由协议按需建立。迁移失败后的无效自有索引需按已有正式修复流程处理，不直接重跑/删除运行数据。

## 基本检查与限制

Java21 Maven -Dmaven.test.skip=true compile、Node20 tsc --noEmit及本轮前端格式检查通过；XML仅做语法解析，没有运行Liquibase迁移。新增协议标记首次编译发现ObjectMapper字段名不符，改用既有OBJECT_MAPPER后重新编译。所有HTTP/PG事务、实际驱动、取消/提交竞争、跨进程、进程重启、DDL权限与资源曲线均NOT_RUN，未冒用旧测试数字。

GitNexus：执行仓库CRITICAL（34个直接上游），任务服务/执行器/落库/取消命令为MEDIUM；只新增恢复查询并调整原生API路径，已有查询保持语义。调度配置impact为UNKNOWN，已核对@Configuration/@Bean和已有具名调度使用，并为新观察器绑定独立名称；不把UNKNOWN当低风险。正式包、部署、浏览器/QA/现场/业务验收均未执行。

当前优先完成数据库、API和离线文件，三类接入不依赖先引入MQ。MQ只在实际出现队列事件输入时再按真实协议实施，不阻塞数据库、API和离线文件代码。

锁与快照语义核对参考[PostgreSQL advisory locks](https://www.postgresql.org/docs/current/explicit-locking.html#ADVISORY-LOCKS)及[Repeatable Read](https://www.postgresql.org/docs/current/transaction-iso.html#XACT-REPEATABLE-READ)：会话锁跨事务回滚保留、会话结束释放；重新开始观察事务后再读取原提交回执。此文档核对不替代实际目标库验证。
