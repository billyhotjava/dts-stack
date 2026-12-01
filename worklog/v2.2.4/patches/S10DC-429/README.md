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

## 补充：运行计划报"外部上游版本、数据结果或运行目标已变化"（12-01，已更正）

84.99 质量部 · 部门公共层 · 任务 r1（`a695b9a4`，11 个模型）创建运行计划返回 409 `MODEL_OPERATIONAL_UPSTREAM_UNAVAILABLE`。

### 原因

- 任务依赖包 `b8901423`（`.dts-generated-dependencies.json`）把 `biz_dwd_quality_goal_period` 固定为外部上游。该模型是 dbt 视图（`materialized='view'`，库里 `relkind='v'`，观测 `actual_type='VIEW'`）。同批导入的 `biz_ads_quality_goal_exception` 也是视图。
- 视图建好即完成，不会有数据运行记录。旧平台的默认任务只列写入表，视图选不到（13 个模型只列出 11 个），依赖视图的两个汇总模型就把视图当成要数据记录的外部上游，运行计划因此一直失败。
- 时间线（北京时间）：11-30 17:41 导入 5 个新模型，17:48 视图建好；17:50–22:55 多次"同步默认加工任务"失败（服务端日志无记录，页面只有"同步默认任务失败。"）；23:00 平台重新部署后 23:02 同步成功，生成 `b8901423`；`a695b9a4` 23:04 用同一个包部署。
- 视图问题由另一会话修复：`6339234dc` 部署任务时把视图定义写进依赖包、运行时作为临时节点展开；`31d1f28a7` 默认任务同步纳入视图。修复只对新生成的依赖包生效，`b2d54c8f`、`a695b9a4` 需要重新同步或重新部署。详见 `dbt-input-view-lifecycle.md`。

### 我的提示改动（更正）

- 我曾把它判断为"上游只建了表、还没跑数据"，`b8558f786`、`53465094c` 的提示让用户去运行它或把它加入任务。对视图来说这两件事都做不到，提示是错的。12-01 08:13:52 用户在 84.99 实际看到了这条错误提示。
- 更正后：依赖查询带出观测的对象类型。上游是视图时提示"是视图，本任务的依赖包里没有它的定义（任务部署较早，或部署时视图还没在当前环境建好）。请确认视图已建好，再重新同步默认加工任务或重新部署本任务"；是表时才提示先完成数据运行。版本不一致、运行目标不同仍点名上游模型。
- `OperationalModelDependenciesPostgresIT` 的建表脚本补上 `modeling_execution_binding_scope_archive`、`modeling_ods_target`、`modeling_ods_rebuild` 及观测表的 `data_source_id`、`object_id`、`actual_type`，7 项通过（含新增的视图类型断言）。
- 53465094c 的 84.99 构建（镜像 `9301f35af8c2`）和部署已被另一会话的 `6339234dc` 镜像替换，不再单列。

### 视图清单的两处修正（review 6339234dc、31d1f28a7）

- 同步预览、自动跟随和重算预览都要读任务旧依赖包里的视图清单，旧包目录不存在时直接报错。84.99 上"部门公共层"的两个默认任务 `c81412ca`、`f748a937` 已缺包，同步弹窗会打不开，而重新同步正是补包的办法。改为：包目录不存在时视为没有记录的视图；包存在但校验失败仍报错。
- 自动跟随原样复制旧清单，视图换版本或被删除后不更新；被删的视图还会让运行计划弹窗和重算预览报"找不到模型"。改为：自动跟随按当前已核验的视图刷新版本，删除或失效的去掉；运行计划弹窗和重算预览只列仍然存在的视图。被删的视图不会有输出在读（删除被读取的模型会被拦下），从清单去掉不影响运行。

## 页面验收

未执行，需登录 84.99：

1. 默认加工任务（`b2d54c8f`）重新同步前创建运行计划，应提示 409"上游模型 biz_dwd_quality_goal_period 是视图，本任务的依赖包里没有它的定义……"，不再是 500。重新同步默认加工任务（弹窗列出 13 个模型，两个视图类型为"视图"）后可以创建。
2. 对用到共用 STG 的模型（如 `dim_quality_goal_standard`）单独发起建表，应成功且库里不再出现 STG 视图。
