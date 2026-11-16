# 2026-11-16：设计保存按来源元数据校验

F3/S2/T01、T02的源码子范围，也是历史设计派生新草稿所需的保存校验前置；S3/T03历史恢复动作尚未由本片实现。

交互创建ModelSpec和updateDefinition改为验证已确认来源元数据：服务端租户、当前actor、规划维护范围、锁定来源绑定、来源kind/ref/resolvedVersion、定位的规范身份以及来源归属授权。查询/权限失败沿原异常传播；错误或过期token仍拒绝，不能据客户端表名自动猜来源。

新增ModelSpecSourceValidationPort.isDefinitionBinding，实际adapter只读取锁定绑定及既有来源范围，不调用SourceReferenceResolver.resolve/resolveForExecution/readFields，不要求ODS数据已经装载或业务数据源健康。不伪造字段、不把不可达当成空数据，也不授予数据读取权限。

原来源绑定元数据检查提取为同一adapter的confirmedLocator供离线/实时分支复用；实时身份、可用性与版本复核继续执行。普通update、离线包createImported、已发布dbt编辑分叉、编译/执行/接入目标沿用原实时校验路径，本片不借机扩大这些业务入口的语义。F2共享目标Service/Resource/DTO未改。

新增校验没有catch；仅共享原有无效定位处理，身份/元数据故障及来源范围拒绝保持真实异常。新分支不是对实时失败的catch后降级，而是设计保存明确选择的独立元数据规则。

[实现、TDD和312项回归](../../../it/f3-modeling/implementation-definition-source-metadata-20261116/README.md)。正式构建/交付、部署、认证完整页面和业务验收未执行；历史恢复、所有存量入口迁移和完整S2验收继续实施。

## 2026-11-16 目录结构复制独立读取

CATALOG_TABLE结构复制使用新增专用目录元数据读取，保留原权限、500字段、模型/预览版本检查和原执行来源读取。定义指纹排除运行证据，包含表/字段状态及富字段元数据；旧普通/API运行指纹黄金值保持。415项源码回归含65项真实PostgreSQL通过。[契约](definition-schema-copy-contract-20261116.md)与[证据](../../../it/f3-modeling/implementation-definition-schema-copy-20261116/README.md)列出物理映射元数据版本、actor草稿历史及正式交付的剩余范围。Task不关闭。
