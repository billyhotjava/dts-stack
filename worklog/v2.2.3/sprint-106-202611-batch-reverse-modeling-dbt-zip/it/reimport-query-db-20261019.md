# S106 F5-T01 重导差异查询验证

远程鲲鹏 /opt/prod/s10/v2.2.3，v2.2.3。新增 ModelImportReimportQueriesDbTest，执行实际 ModelSpecImportPreviewRepository JDBC 方法。

## 数据与范围

- 临时独立 postgres:17.6，arm64，镜像 ID sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608。仅用于源码测试，不是 DTS 交付镜像或部署环境。
- 每用例创建 s106_reimport_<随机值> schema，finally/AfterEach 清理；容器由脚本 EXIT trap 删除，正式 /data/dts-stack 未操作。
- 目标列类型读取正式 20260714-01、20260719_03、20260720_02、20260724_02 变更集，重置列核对 20261014_01 声明。生产写入值使用 ModelStatus 和 ImplementationMode 枚举。建模字段之外的表列、索引与约束不在最小测试投影中，本结果不能宣称已完成全量迁移验收。

## 结果

Maven 正式测试入口，显式提供 jobs.db.url，4 项全部通过，无失败、无跳过；用例耗时约 2.5 秒。日志 /tmp/s106-reimport-query-db.log。

1. SQL 当前产物：更晚的旧模型修订、错误校验和、旧实现修订、其他项目/标识/归属、宏、非 SQL 及失败产物都不会盖过当前 SQL；IMPORTED/COMPILED 可读；模型校验和变化且无对应产物时返回不可用。
2. 隔离与重置：其他租户、未知模型、已重置实现、模型与实现租户不一致时均不可读。
3. 下游范围：只返回同租户当前契约未归档依赖模型；排除自身、空依赖、无关模型及旧契约。跨规划项仍交给现有服务层按权限脱敏。
4. 205 条下游：稳定按名称排序，只读 201 条，首末为 model-000/model-200。

现有两条生产 SQL 无需修正，本切片增加数据库验证证据。F5-T01 的非模型下游资产仍未实现。

源码/测试：PASS。正式构建/交付包：NOT_RUN。容器部署：NOT_RUN。真实页面：NOT_RUN。测试容器及 schema 已清理。
