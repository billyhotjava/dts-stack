# F3运行版本与资产登记编码证据

本批编译与静态检查；新增功能/SQL/回归用例均NOT_RUN，按用户要求在全部代码完成后统一执行。

- test-compile.log：-DskipTests=false test-compile，只编译，不运行测试。
- typescript.log与biome.log：前端类型与所改组件静态检查，非浏览器验收。
- source-hashes.json：本批源码及迁移的冻结校验值。
- gitnexus-index.log与graph-review.json：索引与提交前变更分析（完成后写入）。

正式构建/交付包、容器部署与真实页面验收均NOT_RUN。

归档日志仅移除终端控制序列和行尾空白；原始日志保留在开发机/tmp/f3-asset-handoff-*.log。
