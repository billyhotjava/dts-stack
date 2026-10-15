# 离线文件入湖后自动采集结构

排查基线：`v2.2.3` / `84cb163c6e1b0e3e376bef3fd9a1f67b68bd2d84`。完成时合入远端至 `cf0c11cf8`，保留既有文件单表元数据及密级发布修复。

## 行为与范围

- 自动采集默认开启；显式配置或页面关闭开关后，不触发入湖后的自动采集。
- 文件入湖执行成功并且平台映射事务提交后，异步采集任务声明的目标数据源。
- 保存任务、执行失败/取消、事务回滚、缺少目标数据源标识，不触发扫描。
- 复用 JDBC 结构采集和运行历史。同一数据源的待处理请求合并；扫描中再次入湖会安排后续扫描，与定时批次串行执行。
- 页面发现已完成采集的时间发生变化时刷新任务、表列表、详情与历史；“刷新任务”也刷新这些内容。
- Cron 保留周期采集职责，默认仍是北京时间每天 03:00。

## 验证

### 后端（本机补充验证，不替代远程 ARM 构建）

正式 Maven 测试入口：

```sh
cd /opt/prod/s10/v2.2.3/source
TESTCONTAINERS_RYUK_CONTAINER_IMAGE=testcontainers/ryuk:0.14.0 mvn -B -o -pl dts-platform -am -Dapi.version=1.44 \
  -Dtest=CatalogAutoSyncDefaultsTest,JdbcIntegrationCoordinatorAutoSyncTest,OdsTableMappingAutoSyncEventTest,CatalogSyncResourceJdbcRunStateTest,OdsTableMappingSyncServiceTest,RoutineCatalogSyncSourceContractTest,IngestionTaskProxyResourceTest,OdsManagedFileClassificationTest,CatalogLineageResourceFileExecutionTest,CatalogLineageResourceIngestionExecutionTest,JdbcCatalogSyncLandingProvenanceIT \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

92 项通过，无跳过，其中 5 项使用真实 PostgreSQL 18.4 测试容器。覆盖默认开关、成功事件、失败/取消/声明不触发、目标数据源范围、事务提交与回滚、重复事件、扫描期间再次入湖、定时批次期间入湖、不可用数据源、失败记录、单表入湖的密级发布和既有任务代理接口。

测试进程指定 Docker API 1.44 和本机已有的 Ryuk 0.14.0，以兼容 Docker 29 并避免下载不可达的旧辅助镜像；未修改 Docker 或用户级配置。

JaCoCo 本次修改的可执行行覆盖率：`CatalogFeatureProperties` 100%，`OdsTableMappingSyncService` 100%，`JdbcIntegrationCoordinator` 89.3%。这是修改行覆盖率，不是整个服务的全量覆盖率。

合并远端前，扩展运行曾出现一项既有 API 校验测试失败：测试期待缺少 `qualifiedName`，实际首先报缺少 `executionSequence`。随后合入的远端修复补齐了该测试输入；最终 92 项回归包含该测试，并全部通过。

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

本记录覆盖本机源码、自动化测试和模拟后端的浏览器检查。远程鲲鹏开发目录尚有他人未跟踪的 `worklog/v2.2.3/s10/202610/proposal1014.md`，依照干净工作区要求，未在其中构建或覆盖他人文件。正式远程交付包/镜像、部署目录发布以及真实环境页面验收尚未执行。
