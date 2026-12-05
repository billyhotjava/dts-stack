# V225-F9 2026-12-05 复核与本机验证

分支 `v2.2.5`，基础提交 `c4f9a375e`，受测范围包含本机 F9 改动。

## 中断点复核

| 发现 | 修复 |
| --- | --- |
| 混合同步请求包含未启用的 OM 时，原先可能已经启动 JDBC 或 Inceptor，再返回 HTTP 409。 | 请求在调度任何采集前校验 OM。 |
| 单表处理失败可能只增加错误计数，采集历史仍标为成功。请求异常正文也可能进入历史。 | 采集历史按失败记录，保留已完成的数量和必要的响应状态。 |
| 待审批的旧批次可能覆盖源端缺失标记，审批发布与同步还可能并发写入。 | 拒绝已标为源端不存在的旧观测批次，发布和同步共用事务级咨询锁。 |
| 免审批同步、历史缓存和旧元数据直读可能带出样例或取值类探查统计。平台同步配置未接入现场内部库禁止清单。 | DTS 采集和读取统一过滤探查统计，应用与兼容 Compose 接入原有禁止清单。 |
| 旧配置用单数 `owner` 与 `domain` 请求表字段。OM 1.11.5 校验字段名，要求 `owners` 与 `domains`。 | 平台将现有配置的字段名转换为接口用名，保持完整的返回列表，并为使用单一负责人和域的现有映射提供首项。 [OM 表接口](https://github.com/open-metadata/OpenMetadata/blob/1.11.5/openmetadata-service/src/main/java/org/openmetadata/service/resources/data/TableResource.java) · [OM 字段校验](https://github.com/open-metadata/OpenMetadata/blob/1.11.5/openmetadata-service/src/main/java/org/openmetadata/service/util/EntityUtil.java) |
| OM 1.11.5 的分页表列表不能依赖字段级探查数据。 | 对获准的精确 FQN 读取最新探查结果。单表探查请求失败时保留其缓存并继续同步其他表。 |

GitNexus 将协调器的传递影响标为 `CRITICAL`，资产详情转换和旧的 OM 表直读方法标为 `HIGH`。协调器的深层结果包含历史文档与前端入口，已核对直接生产路径分别为定时和手工采集、资产详情与治理返回、旧的元数据详情及血缘和质量调用。本轮相应变更集中在采集结果判定、发布互斥和探查字段投影。

## 本机证据

| 核验 | 证据 |
| --- | --- |
| 后端定向回归 | 共 8 个测试类、76 项均通过。覆盖分页、源端缺失、旧批次、单表失败、混合同步、允许表的探查读取、权限和历史缓存。其中 `OpenMetadataSyncRepositoryIT` 的 3 项在隔离 PostgreSQL 17.6 中检查源端身份、事务级锁和待审批查询。 |
| 前端测试 | 10 项组件和 CSS 测试、12 项源码和路由契约测试通过。独立类型检查及 `pnpm build` 的 `LEGACY_BROWSER_BUILD=1` 构建通过。 |
| 本机页面 | Chromium 95.0.4638.0 验证构建产物的 `/catalog/datasets/:id?tab=schema-contract`，使用合成接口数据。1366×768 与 390×844 下检查空值率 20%、零值、尚未探查、抽样 10% 与禁止字段。两个尺寸均无控制台错误、页面异常或 HTTP 错误，窄屏字段表内部横滚。 |
| 部署配置 | App 和 legacy Compose 本机解析与 legacy v1 插值检查通过。默认探查 FQN 列表为空，现场按逗号填写批准的数仓表 FQN 后才读取该表的已有探查结果。 |

## 等待现场执行

25.38 的 OpenMetadata 当前未配置访问令牌，资产、探查和字段血缘没有可验数据。需先完成隔离样本的结构采集和探查写入核对，由实测决定范围、超时、并发、采样和调度窗口。字段血缘采用同一次 dbt 构建产物分别运行 DTS 与 OM，再依 D6 决定是否接入。正式 ARM64 构建、容器部署与实际数据的页面验收待执行。 [25.38 只读基线](20261205-2538-openmetadata-baseline.md) · [联合验收计划](acceptance-plan.md)
