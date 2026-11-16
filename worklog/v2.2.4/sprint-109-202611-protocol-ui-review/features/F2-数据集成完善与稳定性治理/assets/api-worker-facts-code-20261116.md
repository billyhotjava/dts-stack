# API工作线程观察与详情提示（2026-11-16）

归属F2/S7/T02、S12/T01，沿现有接入事实接口及任务详情补充，不增加菜单或全局状态机。本轮按用户要求只基本编译，不写或执行测试。

ApiExecutionWorkers的占用记录关联原executionId，观察阶段为STARTING、RUNNING、STOP_REQUESTED、COMMITTING、FINISHING；不返回异常/凭据/线程对象。ApiIngestionExecutor只读转交观察，GET tasks/{id}/facts新增apiWorker（scope=LOCAL_PROCESS、executionId、phase、独立observedAt）。元数据接入事实仍由IngestionExecution持有，该观察不改变执行终态或提供跨模块canPublish判断。

本进程没有相同executionId占用时，phase明确UNKNOWN：没有本地线程记录不能证明其他实例或底层操作已停止。接口不因此修改执行记录、解除目标占用、重放任务或清理外部数据。永久进程故障与外部提交不确定仍属于恢复验收边界，不能用此观察替代持久停止回执。

现有任务详情的数据状态组件只在相同最近执行ID上展示“等待底层操作停止”或“确认数据提交结果”，UNKNOWN不渲染假停止提示。保留原刷新、错误提示、请求序号隔离及完整任务页面。

Java21 Maven -Dmaven.test.skip=true compile、Node20 tsc --noEmit通过，仅格式化本轮两个前端文件。没有运行单元/集成/浏览器/性能/迁移测试。真实SQL、线程中断/停止、负载均衡下观察、容器关闭、正式包、部署和业务验收均NOT_RUN。

GitNexus预影响：Facts服务LOW，工作线程组件LOW，API执行器既有分析MEDIUM。React组件impact为UNKNOWN，已核对AccessPlanDetailPage中的唯一产品导入/渲染入口，不将UNKNOWN理解为未使用或全仓安全；新接口字段为增量只读契约，前端字段可选以支持前后端交付顺序。提交前再运行scope=all图分析。
