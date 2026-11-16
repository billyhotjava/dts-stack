# 文件范围覆盖与数据库回看/时区代码（2026-11-16）

当前用户要求：先完成剩余编码，逐项确认所有适用编码工作完成后，再统一开展全量测试。本批只进行Java compile、前端tsc及必要静态/图检查，不新增或运行测试，不把编译通过当作事务或业务验收通过。

## 文件范围与期次

新增replace_scope，并允许APPEND明确声明scopeCode和periodCode。编码由业务人员输入；不猜月份、组织或文件内业务键。一份选定Sheet/文件批次整体属于所声明范围，正式删除始终限制为本任务和该范围的已登记批次。相同摘要跨期分别处理，APPEND同范围同文件重跑替换自身，文件内内容相同的行保留。

原接入向导增加范围/期次输入、只读批次预览及显式确认；输入、文件、Sheet、字段映射和目标改变时原确认失效，迟到响应不能覆盖新输入。已有详情和复核显示范围模式，没有新增菜单/页面。预览接口复用INFRA_MAINTAINERS权限，只读取物理目标和批次台账，不建表、不回填。

执行前检查预览目标和期望批次；正式目标锁内再次核对。若范围已有更新批次且不是同一有效配置/文件重跑，拒绝覆盖。不同期次不再被同任务的全局“最新尝试”顺序错误阻挡。未标识范围的历史行要求先核对归属或另建任务，不猜测归类；已有范围台账的任务不能无确认切回整任务替换。

目标PG使用public.dts_file_scope_head和public.dts_file_scope_batch记录当前范围头和有效文件批次。固定归属comment及短事务DDL锁防止误用同名结构；它们和业务行删除/插入、原暂存提交标记处于同一目标事务。完整零行仍保留范围头，失败回滚保留旧批次；恢复沿原执行与暂存提交标记，不重读当前配置。

范围模式只支持PG目标，不能与recreate_existing组合。默认整任务替换的安全暂存沿上一批代码；显式旧重建路径的历史边界没有被本批扩展承诺。目标角色须有创建平台运行台账的权限或由DBA预置相同受控结构；权限不足时失败，不能靠临时容器补丁补齐。

## 数据库增量策略

原向导增加严格追加/回看并更新选择及源数据条件确认。严格追加要求增量值按实际提交顺序严格递增；自增ID本身不能证明提交顺序。历史未配置新策略的任务保留其原严格谓词，编辑后由用户明确选择；不自动赋予迟提交保证。

回看模式要求1～16个真实源主键字段，验证JDBC主键元数据，当前支持源/目标同名普通字段和PG目标。时间回看为用户输入1～2592000秒，数值回看为用户输入正数；这些是可配置能力/实现上限，不是现场已确认迟提交窗口。回看下界包含边界，从原成功水位减去窗口；上界继续在运行前冻结并持久化。上界没有增长的执行仍可读回看区间，捕获同水位后提交记录。

目标仅在SOURCE_MANAGED维护边界内核对业务键：空键历史数据拒绝；无适用唯一索引时在原结构事务创建确定命名的唯一索引，重复历史键会失败，不删除数据或猜测去重。沿已有Addax postgresqlwriter update(keys)执行更新/插入，自动列解析完成后再次检查键确实包含在写入字段中。同任务回看并发固定为1，取消中继续占用；共享目标冲突治理仍由S2/T03整体收尾，不能以本批代替该任务。

源主键必须稳定，更新必须推进增量字段，迟提交须落在约定窗口内。超出窗口需要明确补数/全量重取；主键改值、复用及物理删除不由水位推断。物理删除仍需明确删除事件或变更日志协议，不冒充已实现通用CDC。

## 类型化时间边界

源MAX按声明类型使用JDBC LocalDateTime/LocalDate/OffsetDateTime/BigDecimal读取，不借JVM默认时区解释。冻结快照补充sourceTimeZone，保留既有快照读取和不重新生成旧谓词的语义。

时间补数将Instant按配置源字段时区转换成本地时间；带时区字段保留显式偏移。日期补数边界须为源时区零点，夏令时重复/缺失本地时间明确拒绝。起止继续左闭右开，BACKFILL_RANGE仍不推进常规水位。

PG、Oracle、SQL Server、MySQL、DM按各自类型语法生成条件，保留支持精度，超出精度拒绝而不截断。MySQL带时区增量尚需读取会话协议，当前明确拒绝该组合；本地DATETIME路径保留。数值水位经BigDecimal解析，并约束输入长度/精度/指数，防止将任意SQL文本或极端指数作为字面量。字符串水位继续受既有字符范围约束。

语法依据：[PostgreSQL日期时间](https://www.postgresql.org/docs/15/datatype-datetime.html)、[Oracle TO_TIMESTAMP_TZ](https://docs.oracle.com/en/database/oracle/oracle-database/26/sqlrf/TO_TIMESTAMP_TZ.html)、[SQL Server datetimeoffset](https://learn.microsoft.com/en-us/sql/t-sql/data-types/datetimeoffset-transact-sql)、[MySQL CAST](https://dev.mysql.com/doc/refman/8.4/en/cast-functions.html)、[DM时间函数](https://eco.dameng.com/document/dm/zh-cn/pm/function.html)。幂等写入复用[Addax PostgreSQL writer](https://addax.wgzhao.com/6.0.12/writer/postgresqlwriter)已有update(keys)语法，仓库固定插件为6.0.8，源码覆盖层也接受update前缀；真实版本执行仍待统一测试。

## 检查、归属与剩余编码

Java21 -Dmaven.test.skip=true compile、Node20 tsc --noEmit及本批前端格式检查通过。开发中一次基本编译发现补数局部变量重复声明，已修正并重新通过。未执行Liquibase/目标SQL、Addax/Airflow、事务/并发、驱动、页面、Chrome95或现场验证；没有正式构建、打包、部署。

修改前图分析：任务服务MEDIUM（13直接上游）、增量服务MEDIUM（6）、Addax MEDIUM（8）、提交服务MEDIUM（4）。写入说明fileWriteModeLabel为HIGH，新增模式分支保留既有入口语义。枚举/类型/REST类的UNKNOWN已核对真实引用、REST映射及动态路由，不作无影响结论。提交前隔离全仓重新索引、scope=all检查，partial/truncated不能作为通过；工具流程枚举仍有预算上限，空流程不证明无调用。

本批不表示F2全部编码完成：S6/T02准确原文件行号和贴源原值衔接、F3清洗/坏行契约消费、S2共享目标治理、S4资源协调、S10留存诊断和其余跨模块代码仍按任务推进；MQ/协议与外部联调按已确认条件后置。清洗与确定去重继续由F3唯一实现。
