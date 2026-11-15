# 2026-11-16：独立定义发布与撤回后端

远程唯一开发目录116.204.84.99:/opt/prod/s10/v2.2.4，分支v2.2.4，父基线b074017fe；F1/F2其他session改动不纳入提交。

定义事件只引用既有ModelSpec修订/checksum。新发布与撤回不改旧数据发布状态，不调DDL、dbt、任务、质量或目录。真实PostgreSQL验证本地事件/输入/审计事务、并发、撤回、游标和迁移；精确上游引用保留历史。严格权限和专业标准/维度/指标元数据规则继续使用现有边界。

源码与API/SQL测试不等于完整产品验收。前台：继续实施；结构/任务消费者切换与旧发布迁移：待实施；正式构建/交付：NOT_RUN；容器部署：NOT_RUN；真实页面验收：NOT_RUN。没有改运行容器、正式镜像标签或现场业务数据。

最初8项PG测试在显式未实现的服务脚手架下为1通过/1失败/6错误，不冒充旧产品回归缺陷；实现后通过。扩展用例发现几处Mockito异常重设/嵌套fixture问题，修正测试夹具后通过，没有放宽产品规则。

## 最终源码验证

Platform共275项、Common审计目录契约10项全通过，0失败/错误/跳过；其中29项使用真实PostgreSQL。见[日志](backend.log)与[逐套件/场景](test-summary.json)。包括两组并发、草稿竞争、历史快照不可读、相同请求/不同请求、撤回旧版/当前版、不隐式回退、旧请求不重新激活、严格审计失败回滚、依赖FK、历史权限游标、Schema空/非空回滚、Admin目录升级及重放。

[选定类覆盖](coverage-selected.json)只对应本次被测类，不作为全平台覆盖率或业务验收。原始PG红记录见[脚手架阶段](initial-pg-red.log)。测试从远程规范目录执行，使用正式变更XML；只清理独立f3_测试库内随机qa_definition_/qa_revision_ schema，收尾残留计数0。现场库与业务容器未动。

[19个源码/配置哈希](source-hashes.json)与验证版本一致。正式构建、交付包、容器部署与认证页面均NOT_RUN；工作台和旧消费者继续下一片。

## 调用图和最终Review

[图复核](graph-review.json)保留Application/Repository的CRITICAL类风险及原回归测试类HIGH风险。仅增加独立发布事实、精确引用和归档保护，不改旧发布/编译/执行、F2共享目标或数据状态。新符号初次UNKNOWN经路径确认为新建，不按零调用当作无影响。配置文件UNKNOWN已用正式加载路径、三份字典契约及真实迁移测试确认。

[staged](graph/detect-staged.json)和[all](graph/detect-all.json)递归无partial/truncated=true；全仓执行链排名/深度、通配与跨语言链接仍有上限，global_process_analysis=UNRESOLVED；零affected不是无影响证据。HTTP框架入口UNKNOWN按注解和HTTP测试确认。串行刷新为197485节点/502759边；不并发重建同一索引。

最后核对19个源码/配置哈希一致；并行F2提交c31390a7d与这些文件无交集。F1/F2其他工作区改动保留，只提交本片白名单。没有外部消息、部署、hotfix或临时镜像。
