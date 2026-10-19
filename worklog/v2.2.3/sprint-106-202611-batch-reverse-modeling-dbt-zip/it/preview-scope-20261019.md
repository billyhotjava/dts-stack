# S106 F5-T01 预览范围筛选实现记录

源码环境：远程鲲鹏 /opt/prod/s10/v2.2.3，分支 v2.2.3。

- 预览按数据域、分层、是否有变化、关键词组合筛选，再分页。分组读取服务端冻结 proposedModelSpec.domainId/layer，包含归属单项设置和冲突合并结果；不使用可变化的包设置重新推断。
- 数据域名称来自已加载的规划上下文，无新增 API 请求。未绑定数据域与没有模型投影的阻断项分组区分；无分层独立显示。
- 新增数据域/分层列及显示数量，服务器汇总、选择集合和应用决策保持原值。切换范围回到第一页，小结果保留关键词输入；新预览运行按 runId 重建表格，清理旧局部筛选和 SQL 对比。
- 空规划上下文移至既有初始化模块；主页面从 920 行降至 914 行，生成步骤只透传数据域名称。
- GitNexus：PreviewItemsTable LOW，直接调用方 GenerateStep；GenerateStep HIGH，直接调用方 ReverseModelingPage，1 条流程；ReverseModelingPage LOW，直接调用方 DataModelingSurface。已在修改前报告 HIGH 并回归这条入口链路。EMPTY_PLAN_CONTEXT 的图边为空，人工核对其主页面所有读写位置，不能据此视为未使用。

## 验证

RED 70e613c7e：新增 3 项组件用例在旧页面因缺少筛选控件失败，日志 /tmp/s106-preview-scope-red.log。

GREEN：预览筛选 3 项，加上重新预览、布局、大列表、页面路由，共 24 项通过；日志 /tmp/s106-preview-scope-green.log。全项目 TypeScript 通过；变动组件与纯函数 Biome 通过。使用原生 select 和已有分页结构，无新浏览器 API 或 CSS 特性。

源码/测试：PASS。正式构建/交付包：NOT_RUN。容器部署：NOT_RUN。真实页面（含 Chrome 95）：NOT_RUN。jsdom 不替代 Chrome 95 验收。

剩余：下游报表/数据集等非模型资产；findDownstreamModels/findCurrentModelSql 的真实 PostgreSQL 查询验证。F5-T01 保持 IN_PROGRESS。

提交前 detect_changes 为 HIGH：27 个符号、11 条受影响流程，均从 ReverseModelingPage 入口展开。逐项核对差异，主页面仅透传 domains 并迁出空上下文，未改请求、选择、应用与构建逻辑；新范围函数位于独立模块，另做人工核对。证据 stg-scope-green-detect-result.json。

后续补验：findDownstreamModels/findCurrentModelSql 已完成 4 项 PostgreSQL 查询集成测试，详见 reimport-query-db-20261019.md；非模型下游资产仍待实现。
