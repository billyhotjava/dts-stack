# 静态引用复核与调用图限制

日期：2026-11-14。GitNexus query、12项impact及detect-changes均返回无已索引仓库，图风险为UNRESOLVED；原始结果见graph-review-20261114.json。没有将空调用或无索引解释成低风险；未修改产品符号、未提交Git。

- `M.modelEditor`由原`M.workbench`渲染；`M.saveModel`仍由原model-save/未保存离开操作调用，保留字段校验与权限边界。新修订快照接入同一已保存模型对象。
- 原`L.build`和`L.publish`的Demo调用方为`model-delivery-workbench.js`确认处理；现按明确结构/定义操作委托。原隐式计算代码从L.build移除，发布不再等待构建。旧测试中的自动计算断言需要按新流程更新，未宣称全32套旧回归通过。
- 共享`model-delivery-data.js`的两个HTML消费者为`modeling-native.html`和`governance-native.html`；两者在model-input-data之后加载同一model-lifecycle-data，不另建SQL/任务存储。
- 版本UI复用`state.revisions`保存修订，发布/候选复用现有deliveries/published/history，运行复用executions。结构和job是独立事实，并非复制另一份可编辑模型。
- 开发运维通过`DTS_SESSION.read('modelDelivery')`只读消费同一会话，列表是运行记录的视图投影；保留原实例/筛选/日志与各入口。没有向后台发起请求。
- 另一session的ELT编辑器和脚本增强被保留；最终完整Demo输入哈希随验证报告记录，浏览器副本与远程文件逐项一致。

正式产品符号实施前需要恢复可信索引并重新完成调用方、流程与风险分析。本次文本复核和浏览器结果不构成图分析通过结论。
