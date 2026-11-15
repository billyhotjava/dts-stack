# 2026-11-16：独立定义发布与撤回

S1/T02、S3/T04、S10/T01源码子范围；前台源码/组件接入见后续记录；结构/任务消费者切换、旧发布迁移和正式交付未完成。F2共享符号不修改。

## 唯一内容与事实

继续以既有ModelSpec不可变修订/checksum为唯一内容，字段/SQL不另存一份。modeling_model_definition_event只追加定义发布/撤回事实，modeling_model_definition_input固定上游修订/checksum并以外键保留版本。旧ModelSpec.status=PUBLISHED、RELEASE/候选及原数据交付路径不变；新定义发布不把草稿改成数据已发布。

独立事件表避免向旧LifecycleEventType写入旧二进制不能识别的新枚举。没有新增转换引擎、SQL台账或跨模块大状态。定义不属于某个执行环境，因此接口不伪造production环境；结构/任务另固定各自环境。

## 接口与请求

现有/api/modeling/model-specs/{id}下增加：
- GET definition-publication：本模块事实及当前调用者的操作能力。
- GET definition-publications：默认20/上限100，beforePublicationId为不透明UUID游标；按历史域可见性过滤，空批次仍可能有下一游标。
- POST definition-publications：revision、checksum、expectedEventId、idempotencyKey、可选comment。
- POST definition-publications/{publicationId}/withdraw：expectedEventId、idempotencyKey、可选comment。

服务端决定tenant/actor；未知JSON字段、错误类型与无效标识400。首次expectedEventId为空，其他请求固定最后定义事件；旧游标不存在404，不回退首批。

Fact的schemaVersion=1、owner=MODELING_DEFINITION；modelSpecId/savedDefinition固定当前已保存设计，lastEventId为本模块证据及CAS指针；currentPublication为明确选中的发布引用，observedAt为读取时刻。state只有UNPUBLISHED/PUBLISHED/WITHDRAWN。canPublish/canWithdraw是本模块当前调用者的请求能力投影，不是免校验承诺，不代表DDL/计算/资产操作许可；写入仍重验规则与授权。缺少新定义事件只表示“独立定义发布记录未建立”，不能把历史数据交付事实推断成新定义事件。

命令返回command原始回执与currentFact分开，replayed标识重放；不返回内部requestHash或幂等键。页记录区分每个publication是否撤回；撤回当前选择不自动选旧版，旧版仍按各自事实决定是否可选。

## 本地事务与权限

发布/撤回复用现有发布职责MODEL_RELEASE_DUTIES、对象维护/退役权限和当前/历史所属域维护权限，未放开ADMIN或跨部门权限。权限校验后锁定同一模型root，模型修订和定义事件预期值不一致409。同动作/键/actor/规范化内容的重放返回原回执；键用于其他内容409。重放旧发布不重新激活被撤回的引用。

发布复用定义规则、维度和标准版本/覆盖策略；物理来源只核对已确认绑定、版本、定位及归属，不调用实时源解析或读取业务行。上游固定历史修订，新增草稿不使原pin变成最新版本；类型/分层/域和部门边界仍保留。指标复用专业服务读取明确已发布历史版本，新草稿不覆盖旧版本，退役指标不能供新选择。合计最多200个来源/业务引用，写事务上限30秒，无自动重试。

发布写事件、上游引用与严格审计在本地事务中完成。字段密级只按既有可选策略核验声明，不在此传播资产密级或授予数据权限。无DDL、dbt编译/build/test、质量、目录登记、任务部署/取消。撤回只限制后续选择，已有固定引用任务不因此停止。

## 一致性与旧操作

保存r4草稿保留已发布r3；撤回旧publication保留新head，撤回head令选择为空，不暗中回退。发布记录及上游修订外键禁止永久删除被引用历史；原删除边界仍返回in-use冲突。仅有定义发布历史的草稿可在所有可选定义撤回后归档，不冒充已经执行过计算。

只读接口使用重复读快照；事件顺序用数据库序号，不依赖时钟排序。读取或权限失败不转成未发布/空成功。原数据发布、结构、任务、质量和目录不消费本接口的权限标记，按自己的事实计算动作。

## 迁移、审计与交付

Platform追加两张表及索引，不改既有内容/状态；空表可回滚，已有发布事实时保留扩展schema供旧应用回退，禁止回滚丢历史。Admin追加两项审计目录，旧分类不覆盖；三份正式运行/离线构建目录一致，动作明确为“发布模型定义”“撤回模型定义发布”。

真实PostgreSQL验证同键/不同键并发、草稿竞争、审计失败回滚、输入引用外键、跨租户查询、撤回/重放、游标/历史权限、迁移回滚和Admin目录升级；不把测试数据库当现场数据验收。旧数据发布回填、完整物理/任务消费者、前台与真实业务联调继续实施。

当前指标历史读取按专业端标准vN名称定位；其他存量命名尚未验收，保留给S9存量画像/映射核对。不会因命名缺失回退到当前或任意最新指标快照。

## 原工作台接入

定义发布专用弹窗与原版本记录共用独立panel，固定已保存修订而不隐式保存当前编辑。原数据交付动作保留；明确未知结果原键重试、冲突后显式新请求及历史只读。后端仍是授权与事实来源，[前台验证与交付边界](../../../it/f3-modeling/implementation-definition-publication-ui-20261116/README.md)。
