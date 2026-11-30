# S10DC-429 共用 STG 与运行计划报错

[Jira 缺陷](https://jira.yuzhicloud.com/browse/S10DC-429)

## 结论

- 结构构建自 `144a5e0eb`（11-03）起已把导入的 STG 写成临时节点，数据运行通过运行计划把 STG 编进模型 SQL。84.99 最近 40 次运行结果核对：结构构建选中了 STG，但没有任何 STG 节点产出；数据运行不选 STG。现有平台不再建也不读 STG 视图。
- 库里的 STG 视图是旧版本留下的。84.99 的 `biadmin.public` 有 14 个，没有任何对象读取，但都依赖 ODS 表。BI 分析库没有报表或查询使用这些表，目录里只有同步登记和分级传播任务。
- 模型包不需要改，也不需要重新导入或重新发布。质量包 r6 的临时节点改动已撤回。

## 源码和测试

| 提交 | 内容 |
| --- | --- |
| `795204f41415f028901e230e5243d56373b8348a` | 移除结构构建 selector 中不起作用的 STG 选择；启动时清理无人读取的旧 STG 视图；删除函数 v3 拦截"共用 STG 唯一保存者"；运行计划把上游不可用等业务拒绝按 409 等状态返回并写明缺少的模型 |
| `4b40c1d7e5dec80ba149b1019431e24d4c58bea6` | 删除拦截只计模型节点，不把导入时存下的平台宏副本算作共用 STG |

- 清理名单取自平台登记的导入 STG 节点（`modeling_dbt_artifact.node_kind='STG'`，路径 `models/**.sql`），不按名称前缀；同名业务模型跳过。数据库和 schema 取自当前模型构建目标配置。只删除没有其他对象读取的视图（`DROP VIEW ... RESTRICT`，带锁等待上限），仍被读取的保留并在日志中列出读取方，下次启动再试。`dts.modeling.retired-staging-views.cleanup-on-startup=false` 可关闭。
- 本机测试：本次相关测试类全部通过（删除 18、清理 2、运行时规格 14、共用技术依赖 18、导入重置 2、ODS 模板迁移 1、Liquibase 5、写事务架构 1、运行计划接口 5、上游依赖 23）。建模/ETL/模型接口回归 3263 项中 7 个测试类的失败与干净的 `92be8edd6` 完全相同，属既有问题。
- GitNexus 变更检查：风险低，无受影响执行流程。

## ARM64 构建

84.99 `/opt/prod/s10/v2.2.4` 干净工作区快进到 `4b40c1d7e` 后执行 `DTS_BUILD_EXPECTED_SHA=4b40c1d7e... builds/dts-build.sh --image dts-platform --legacy --no-save`，35 项交付契约测试通过。

| 项目 | 记录 |
| --- | --- |
| 构建源码 | `4b40c1d7e5dec80ba149b1019431e24d4c58bea6` |
| 镜像标签 | `dts-platform:1.0.0`（`linux/arm64`） |
| 新镜像 ID | `sha256:bed6ac8be31f534ce1503fdccba478844b217fdcd4deb8c39c6ceb8262d1458c` |
| 构建清单 | `builds/legacy-dist/build-manifest-20261201000709.conf` |
| 回滚镜像 | `dts-platform:rollback-20261201-92be8edd6` = `sha256:bc7d49c74cac5a5f69da486c942df906a783c89e354581d92f3c67d5f89b6efb` |

未生成交付包（`--no-save`），本次只用于 84.99 功能测试。

## 容器部署验证

在 `/data/dts-stack` 用 `docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --force-recreate dts-platform` 定向重建平台。本次未改 dbt 宏和 Airflow 运行文件，部署目录文件未动。

- `2026-11-30T16:11:30Z` 核对容器镜像 ID 为 `bed6ac8be31f`，健康状态 `healthy`，重启次数 0，`/management/health` 返回 `UP`，`bi.test.yuzhicloud.com` 返回 HTTP 200。
- Liquibase 已执行 `20261130-02-model-delete-shared-staging`。
- 启动日志 `event=retired_staging_views_cleaned dropped=14 kept=0`，随后核对 `biadmin.public` 已无 `stg_` 视图，22 张 ODS 表仍在。
- 删除预检查（`p_apply=false`，不改数据）：
  - 单独删除 `biz_dwd_quality_goal_period`、`biz_dwd_eqp_device`、`biz_dwd_quality_issue_v2` 被拒绝。这三个模型同时被下游直接依赖，由原有引用规则先拦下。
  - 质量目标 5 个模型一起删除可通过。
  - `ods_budget_v2` 不再被平台宏副本误拦。
- 新规则在 84.99 数据上的只读演算：`biz_dwd_eqp_device` 列出 `stg_eqp__project_info`、`stg_eqp__snapshot_scope` 的 3 个使用方；`biz_dwd_quality_goal_period` 列出 `stg_quality__goal ← dim_quality_goal_standard`；`biz_dwd_quality_issue_v2` 列出 `dim_boolean_alias` 的 4 个使用方。

## 补充：运行计划报"外部上游版本、数据结果或运行目标已变化"（12-01）

84.99 质量部 · 部门公共层 · 任务 r1（`a695b9a4`，11 个模型）创建运行计划返回 409 `MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE`。

- 任务部署包 `.dts-generated-dependencies.json` 固定的外部上游只有 `biz_dwd_quality_goal_period`（DWD，同一建模计划，r1）。版本与库里一致。
- 它在 dev 只有一条 11-30 17:48 的结构构建记录（`STRUCTURE_BUILD`，空表），没有任何数据运行；也不在任何运行任务里（同计划的两个任务 `a695b9a4`、`b2d54c8f` 都不含它）。所以判为"没有可用数据结果"。
- 旧代码只在完全没有记录时点名模型，有记录但不可用时报笼统的"版本、数据结果或运行目标已变化"。`b8558f786` 改为：不可用与无记录同样点名并说明"只建了表、数据运行未成功或数据已失效"；版本不一致、运行目标不同也点名上游模型。
- 处理办法：它不在本任务里，运行计划对话框无法勾选它。编辑任务把 `biz_dwd_quality_goal_period` 加入任务并重新部署；或另建包含它的任务先跑一次数据，再运行部门公共层任务。提示语同时说明两种情况："本任务里的模型请勾选后一起运行，不在本任务里的请先运行包含它的任务，或把它加入本任务并重新部署"（只勾选部分模型时，未勾选的任务内上游也走这条检查）。
- 本机测试：`OperationalModelDependenciesTest` 25、`ModelRunPlanResourceTest` 5、`PlanOperationalRunServiceTest` 12、`ModelRecomputeUpstreamEvidenceTest` 4 全部通过。`OperationalModelDependenciesPostgresIT` 6 项在一次性 postgres:17.6 上报 `modeling_execution_binding_scope_archive` 不存在，是测试建表脚本落后于查询的既有问题，本次未改该 SQL 和测试。
- ARM64 构建：84.99 干净工作区快进到 `53465094ce163716ebc70fdd346e663733df5403`，`DTS_BUILD_EXPECTED_SHA` 同值，`--image dts-platform --legacy --no-save`，35 项交付契约测试通过，清单 `builds/legacy-dist/build-manifest-20261201074034.conf`，新镜像 `sha256:9301f35af8c2ad3a2eb325f2d62ae64cbb987726894bec902830a7ffdc13de85`。回滚镜像 `dts-platform:rollback-20261201-4b40c1d7e`（即上一节的 `bed6ac8be31f`）。未生成交付包。
- 容器部署：`2026-11-30T23:43:51Z` 定向重建 `dts-platform`，镜像 `9301f35af8c2`，`healthy`，重启 0 次，`/management/health` 为 `UP`，`bi.test.yuzhicloud.com` 返回 200；运行中 jar 的 `OperationalModelDependencies` 已含新提示、不含旧的笼统提示。启动日志另有两条 `deployment_platform_macros_refresh_failed`（任务 `c81412ca`、`f748a937` 的部署包目录不存在），与本次改动无关。
- 页面复核未执行：需登录后对任务 `a695b9a4` 再点一次"生成运行计划"，应提示"上游模型 biz_dwd_quality_goal_period 在当前环境还没有可用的数据结果（只建了表……）"。

## 页面验收

未执行，需登录 84.99：

1. 质量目标运行任务（`b2d54c8f`）只含目标标准和两个 DWS 模型时创建运行计划，应提示 409"上游模型 biz_dwd_quality_goal_period 在当前环境还没有可用的数据结果……"，不再是 500。把 dwd（和 ads）加入任务后可以创建。
2. 对用到共用 STG 的模型（如 `dim_quality_goal_standard`）单独发起建表，应成功且库里不再出现 STG 视图。
