# 2026-11-16：历史设计派生新草稿

F3/S3/T03与S9/T01源码子范围；前台接入和完整正式交付继续实施。

## 命令和来源

POST /api/modeling/model-specs/{id}/revisions/{sourceRevision}/restore。请求只接受sourceChecksum、expectedRevision、expectedChecksum和可选comment；租户、对象和actor由服务端上下文与路径确定。错误字段/类型、无效修订/checksum或超长说明400；当前或来源版本冲突409，不存在/不可读404。结果包含modelSpec新草稿与restoredFrom来源记录，返回新ETag及no-store。

GET /api/modeling/model-specs/{id}/revisions/{revision}/restore-source读取精确修订的恢复来源；先验证目标与来源可读及checksum，正常非恢复修订可为null，缺失或无权限仍是错误。缺少本表记录不推断历史版本一定来自普通保存，旧导入撤销流程继续维护自己的记录。

本接口范围是既有ModelSpec不可变设计快照。ModelDefinitionInputs按actor保存的来源/字段对应开发草稿仍是独立存储，不属于该历史快照；本命令保留这些草稿，不复制或拿最新实现猜补历史对应关系。完整对应关系版本化仍属S3/T01后续，前台须明确提示按新草稿重新确认加工配置，不能宣称完整工程恢复。

用户只提交版本引用，不提交历史JSON。服务端读取既有规范快照并校验内容，保留模型稳定身份和创建时刻，追加当前修订+1的DRAFT。即使内容相同也追加明确的新修订，不覆盖历史。源/目标checksum分别记录，不用任意最新快照替代来源。

命令以明确的当前revision/checksum执行CAS。相同过时期望值再次提交409，不自动重试或自动改用新头。结果未知时先读取当前设计与恢复来源再作判断；本接口不宣称有独立幂等请求回执台账。

## 规则与唯一维护方

沿用模型对象、规划及当前/历史数据域维护/读取权限、规范类型与分层、逻辑维度身份和定义绑定、仓层能力、业务归属、唯一变体、来源元数据、固定上游/维度和依赖环校验。失效来源不回退到最新版本；元数据设计校验不读取业务数据可用性。

本片只接受当前规范DRAFT/PUBLISHED头；旧中间态及其回调迁移仍由S9继续核对，不把这一子范围当成完整状态解耦。

模型类型、规划、分层、加工归属或逻辑维度身份改变须用对应专用流程，恢复不绕开这些边界。已发布头在既有分叉规则下派生新草稿，已发布历史行保持原状态。跨数据域仍遵守既有草稿调整规则，不静默替换已发布头的归属。

DBT_MANAGED的物理字段契约继续归代码维护。历史字段名、类型或可空性不兼容时，明确要求通过对应加工工程提交；兼容的治理信息可恢复。离线工程维护和已转为平台维护的导入ODS结构复用原ModelImplementationMaintenanceService字段结构保护。该校验读取本地维护方/结构来源元数据，不读取任务运行或质量状态；拒绝和读取失败回滚整次恢复，不把失败视为平台维护许可。

源码恢复只复制设计内容。加工SQL/工程文件/实现版本另行管理，未由本命令恢复；发布选择、结构部署、任务与数据事实分别保留。不调用DDL、dbt编译/build/test、运行、质量或目录。

## 本地事务与可回退扩展

public恢复边界在30秒本地事务内完成规范CAS写入、不可变快照、来源关联与严格审计；原发布/已部署引用保留。审计使用既有MODELING_MODEL_SPEC_UPDATE动作，payload明确operation=RESTORE_DEFINITION、来源/目标revision和checksum、actor及说明，不增加一套代码台账或全局状态。

新modeling_model_definition_restore表以租户+模型+目标修订为主键；源/目标均通过revision/checksum外键引用既有修订，目标修订必须大于来源。历史外键防止永久删除被引用版本；仅有恢复历史的草稿可走原归档边界，生效发布/运行等原退役保护继续保留。

Platform master追加20261116_02_model_definition_restore.xml；不回填或改写旧版本。无恢复事实可回滚此扩展表；已有事实时拒绝会丢失来源的schema回滚，保留扩展表供应用二进制回退。新应用仍须按正式迁移/交付流程上线。

[真实PostgreSQL、HTTP与回归证据](../../../it/f3-modeling/implementation-definition-restore-20261116/README.md)。正式构建/包、部署、认证完整页面及真实业务/规模验收均未完成。

## 2026-11-16 历史恢复前台操作

原版本记录嵌入新草稿和按需来源读取。明确来源/current双pin与ModelSpec范围；409重新观察后再次显式确认，网络/5xx保留原pin只读核对expectedRevision+1，不进行无幂等凭据的自动重试。匹配来源记录只证明该修订存在此来源关系，不能单独证明原请求已执行；404不等于没有恢复记录，成功HTTP的null才表示当前可读修订没有独立恢复来源。

已提交回执与列表刷新失败分开，显式打开当前设计复用工作台刷新/未保存保护。服务端授权、当前DRAFT/PUBLISHED与静态维护方边界仍有效。见[界面和行为证据](../../../it/f3-modeling/implementation-definition-restore-ui-20261116/README.md)。
