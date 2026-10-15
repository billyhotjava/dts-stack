# 离线文件入湖后自动采集结构

基线：`v2.2.3` / `84cb163c6e1b0e3e376bef3fd9a1f67b68bd2d84`。

## 行为与范围

- 自动采集默认开启；显式配置或页面关闭开关后，不触发入湖后的自动采集。
- 文件入湖执行成功并且平台映射事务提交后，异步采集任务声明的目标数据源。
- 保存任务、执行失败/取消、事务回滚、缺少目标数据源标识，不触发扫描。
- 复用 JDBC 结构采集和运行历史。同一数据源的待处理请求合并；扫描中再次入湖会安排后续扫描，与定时批次串行执行。
- 页面发现已完成采集的时间发生变化时刷新任务、表列表、详情与历史；“刷新任务”也刷新这些内容。
- Cron 保留周期采集职责，默认仍是北京时间每天 03:00。

## 验证

### 后端

正式 Maven 测试入口：

```sh
cd /opt/prod/s10/v2.2.3/source
mvn -B -o -pl dts-platform -am \
  -Dtest=CatalogAutoSyncDefaultsTest,JdbcIntegrationCoordinatorAutoSyncTest,OdsTableMappingAutoSyncEventTest,CatalogSyncResourceJdbcRunStateTest,OdsTableMappingSyncServiceTest,RoutineCatalogSyncSourceContractTest,IngestionTaskProxyResourceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

68 项通过，无跳过。覆盖默认开关、成功事件、失败/取消/声明不触发、目标数据源范围、事务提交与回滚、重复事件、扫描期间再次入湖、定时批次期间入湖、不可用数据源、失败记录和既有任务代理接口。

JaCoCo 本次修改的可执行行覆盖率：`CatalogFeatureProperties` 100%，`OdsTableMappingSyncService` 100%，`JdbcIntegrationCoordinator` 89.3%。这是修改行覆盖率，不是整个服务的全量覆盖率。

扩展运行 `CatalogLineageResourceIngestionExecutionTest` 时发现一项失败：测试期待缺少 `qualifiedName`，实际首先报缺少 `executionSequence`。相关生产文件和测试文件与基线相同，本修复未修改它们。扩展运行总计 71 项，70 项通过，1 项失败；保留该结果，不将其计为通过。

### 前端与浏览器

- `pnpm exec vitest run src/pages/catalog/MetadataPage.auto-sync.test.tsx`：3 项通过。
- `node --test src/pages/catalog/MetadataPage.source-contract.test.ts`：1 项通过。
- `pnpm exec tsc --noEmit`：通过。
- Biome 对修改的 TSX 文件格式化检查：通过。
- `bash tests/test_platform_tests_compiled.sh`：通过，保留仓库原有 5 项有归属的编译豁免。
- Playwright 使用真实页面组件和模拟后端，在 `1366x768`、`390x844` 检查默认开关、新表自动刷新、手动刷新，未发现控制台或网络错误。浏览器检查不等同于真实环境验收。
- 兼容性检查：新增代码使用 React hooks、Promise、普通字符串和集合操作；未新增 Chrome 95 不支持的浏览器 API 或 CSS。未运行真实 Chrome 95 浏览器。

诊断日志和浏览器截图在本机 `/tmp/dts-auto-catalog-*20261015*`，浏览器报告为 `/tmp/dts-auto-catalog-browser-20261015/results.log`。

## 交付阶段

本记录覆盖源码、自动化测试和模拟后端的浏览器检查。正式交付包/镜像、部署目录发布以及真实环境页面验收尚未执行。
