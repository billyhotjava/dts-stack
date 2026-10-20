# 升级保留范围与验收：大屏、用户（2026-10-20）

本次目标：新版运行在旧 PG 副本上；大屏定义、数据绑定、原链接、版本、授权及 dts_admin 用户、组织、角色关系保留。旧 dbt/建模元数据允许归档清理和重建；业务仓库表与大屏查询依赖仍需保留。

旧机 116.204.25.38:/opt/s10-stack/06patch 保持原服务。新机 116.204.84.99:/data/dts-stack 保留升级旧库副本；本次不切回演练前的新库。全部 23 条 DAG 暂停至模型/外部连接核验。

## 当前证据

- 大屏冻结清单为 3 屏、0 版本、0 授权，旧库与升级副本内容 TSV 一致。
- dts_admin：5 用户、2 角色成员、1 自定义角色、3 组织，人员档案/角色分配表本来为 0；所有 06patch 原有字段指纹一致，包括用户 ID、启用状态、资料、原角色字段和审计字段。
- 新版新增的五个用户同步/来源字段、角色表 keycloak_id 不计入旧字段对账；新增用户 access_state/sync_state 实测均 ACTIVE/SYNCED。自定义角色全部字段仍纳入对账。
- Keycloak S10：7 个身份（含服务身份）、5 条凭据、40 条角色映射、0 条组成员，内容指纹一致。对账 SQL 只输出计数、ID 和指纹，不导出联系人、密码/凭据内容。
- 此处用户对账是 10-20 两机当前只读基线；现场必须在冻结时导出，升级后再比较。

## 本轮修复与执行边界

原有故障：新平台缺少大屏密级快照，旧屏草稿 403、预览 409；旧甘特 SQL 中内置 repeat() 被共享只读来源校验拒绝。

源码修复：

1. 只读 SQL 的内置函数支持 repeat(text,count)，要求两个参数；自定义 schema 函数、写 SQL、危险嵌套和数据质量函数策略保持原限制。
2. 新增 AnalyticsClassificationUpgradeWorker，启动 60 秒后复用现有 AnalyticsClassificationMigrationService，按每批 25 项补齐历史消费资产密级信息；平台稍后启动时每 60 秒重试。
3. 只在发现未归档、有既有密级下限、尚无 snapshot/derived_at/evidence 的旧大屏时创建固定幂等迁移批次。新建的阻塞草稿及无密级资产继续原处理流程。
4. 使用原手工下限、真实来源和正式服务凭据派生，不新增角色、不把原屏改成公开、不清空内容。PAUSED 和 APPLY_COMPLETE 状态受到尊重；失败项及原因保留在现有迁移台账。
5. 显式提供元数据库的默认 JdbcTemplate；业务查询库继续用其限定名称，避免启用查询库后迁移误连。双数据源 Spring 上下文回归先复现 warehouse/metadata URL 错配，再验证修复。
6. 批处理先处理 PENDING 项，再重试 FAILED 项，避免坏草稿占满小批次、阻塞后续正常大屏；使用真实 H2 台账 SQL 验证了该场景。
7. 迁移台账的 JDBC 时间参数使用 java.sql.Timestamp；真实 PG 17.6/实际驱动回归覆盖 dry-run、pause/resume、apply 和时间读取，全部只写会话 TEMP 表。
8. 甘特设备名称兼容 06patch 的“重大项目”显示字段：仅缺少新版名称时回退，移除显示用层级线和精确编号后缀；稳定设备 ID、父子关系、来源 SQL 与大屏定义不变。
9. 可通过正式配置 dts.analytics.classification-upgrade.enabled=false 关闭自动补齐；不要现场直接修改部署文件，按发布配置流程处理。

已有未绑定数据库的导入草稿会继续报来源缺失。不得为了让迁移批次全绿删除草稿、猜数据库、去掉来源或伪造快照；先对照旧版确认该草稿原本是否可运行，保留内容和错误记录。

## 正式发布与实际页面结果

2026-10-20 已将同一干净提交 3b8b5f30269e46f6cec556ddb38c6176ec02043e 的三项应用正式构建、打包并发布到新机旧库副本。原账号登录、列表、编辑及预览已实际通过；大屏 3 eqptest1 返回 28 个组件。没有保存或修改原大屏定义。

- 源码验证：后端 104 项定向回归通过（含真实 PG TEMP 表、双数据源、迁移重试、只读 SQL 边界）；甘特相关前端 47 项通过。新增的 3 个旧名称回归在修复前全部失败，修复后通过。
- 正式构建：27 个构建契约通过；前端执行完整 tsc 和 pnpm build，LEGACY_BROWSER_BUILD=1，目标 Chrome 95。三镜像严格使用正式 imgversion.conf 中的 :1.0.0，架构均为 ARM64，revision 均为上述提交。
- 正式包：builds/offline/screen-preservation-3b8b5f30269e46f6cec556ddb38c6176ec02043e.tar.gz，约 997 MiB；SHA256 9008bac32841d22a7331f243688db03fb5d83640c2b311dd1b45702cdb89c882。
- 容器发布：正式 plan 的运行文件/归档校验通过，Compose/env/risk 三份差异为空；从正式包加载镜像后，由部署 Compose --no-deps --no-build --force-recreate 重建所选三服务。17 常驻运行、3 初始化退出 0；其他容器镜像 ID 和站点 .env 不变。
- 真实 Chrome 154：1366×768、768×900；6 个核心指标与旧版一致：12 台、50%、35.4%、2 个、2,957.7 万元、40.4%。甘特原设备名称恢复，20 行展开/2 行收起及月/季度切换通过；本轮控制台/HTTP 错误均为 0。窄视口按原大屏比例缩放，不代表增加了移动端布局。
- 页面验收前执行完整刷新；只跳转相同 hash 路由会继续使用浏览器内存中已加载的旧 JS。本轮先确认了该现象，再以忽略缓存的整页刷新载入新资源完成复测。客户使用 Ctrl+Shift+R / Ctrl+F5 后再验收。
- 最后一次用户/大屏指纹对账在发布后再次通过。另对 Keycloak 9 条用户属性、0 条 required action 做了两机只读补充比对，结果一致。

选中镜像实际 ID：

| 正式引用 | Image ID（sha256） |
|---|---|
| dts-platform:1.0.0 | e5ca7eee0531a7ccf28b22f0937b2be72dd43eb6b68ddb063ccfb25335ce591b |
| dts-analytics:1.0.0 | 63768a566ccb317de1e6523b449651ce24a9782366a6a94ea448097ff0dc639b |
| dts-platform-webapp:1.0.0 | b0b47ce6a087198d0301cf36a520dcaf6f6a78068fee3132a43c7a2c4e9d399b |

自动密级批次当前 **FAILED：3 项中 2 APPLIED、1 FAILED**。大屏 1、3 已补齐；大屏 2“导入大屏1”的原库定义中就有 12 处字面量 {{DATABASE_ID}}，从未绑定真实数据源。该屏完整保留，继续阻塞并记录来源错误；没有猜库、清空或降低密级。不能将批次整体记为通过，也不能把该旧模板失败记为升级丢屏。应由原业务负责人确认它是待配置草稿，或补齐真实数据源后重试。

原账号只拥有大屏 3，本轮真实页面验收覆盖该屏；大屏 1 仅完成内容/迁移对账。样本为 3 屏、0 版本、0 授权，不能代表客户大量已发布屏、原链接和权限场景。实际 Chrome 95、客户全量屏、dbt/Airflow 写入及旧镜像/原新库回退尚未验收；23 条 DAG 全部暂停，活跃运行/任务和复制后新运行均为 0。

## 现场对账命令（Bash + 容器 psql，无宿主机 Python/jq）

两机分别使用对应的 PG 容器，将同一已校验工具附件的 upgrade 目录设为 DTS_OPS。输出保存到外部私有目录；旧机在冻结后、新机在升级后执行。

~~~bash
set -euo pipefail
umask 077
DTS_PG=dts-stack_dts-pg_1
DTS_OPS=/data/dts-upgrade-tools/本次已提交工具版本/upgrade
DTS_CHECK=/data/dts-upgrade-evidence/本次编号/private/preservation-after
install -d -m700 "$DTS_CHECK"
docker exec -i "$DTS_PG" sh -c \
  'exec psql -X -q -U "$POSTGRES_USER" -d dts_admin -v ON_ERROR_STOP=1' \
  < "$DTS_OPS/admin-inventory-tsv.sql" > "$DTS_CHECK/admin.tsv"
docker exec -i "$DTS_PG" sh -c \
  'exec psql -X -q -U "$POSTGRES_USER" -d dts_keycloak -v ON_ERROR_STOP=1' \
  < "$DTS_OPS/keycloak-inventory-tsv.sql" > "$DTS_CHECK/keycloak.tsv"
docker exec -i "$DTS_PG" sh -c \
  'exec psql -X -q -U "$POSTGRES_USER" -d dts_analytics -v ON_ERROR_STOP=1' \
  < "$DTS_OPS/screen-inventory-tsv.sql" > "$DTS_CHECK/screens.tsv"
# 将冻结输出复制为独立的 preservation-before，不能覆盖。
DTS_BEFORE=/data/dts-upgrade-evidence/本次编号/private/preservation-before
for DTS_KIND in admin keycloak screens; do
  diff -u "$DTS_BEFORE/$DTS_KIND.tsv" "$DTS_CHECK/$DTS_KIND.tsv"
done
~~~

预期：三份 diff 全空。新增字段不应让旧字段对账误报，旧字段不能在“忽略新增字段”的名义下被丢弃。新增的 Keycloak 身份、凭据或权限关系也必须单独核实，不能默认为升级所需。

检查补齐台账：

~~~sql
SELECT id,status,total_items,applied_items,failed_items,last_error
FROM analytics_classification_migration_run
WHERE idempotency_key='upgrade-v2.2.3-legacy-consumers';

SELECT entity_type,entity_id,decision,status,error_message
FROM analytics_classification_migration_item
WHERE run_id IN (
  SELECT id FROM analytics_classification_migration_run
  WHERE idempotency_key='upgrade-v2.2.3-legacy-consumers'
)
ORDER BY sequence_no;
~~~

实际在 dts_analytics 库运行上述只读 SQL。不要只看 run 状态，逐项核实 FAILED/SKIPPED。管理员仍可使用原迁移接口暂停、恢复或重试；自动执行本身不依赖新增管理员账号。

## 必须通过的业务验收

- 原用户原凭据可登录，用户资料、启用状态、组织和角色没有丢失或扩大。
- 原可用大屏在原用户下仍能列出、打开草稿、预览/播放；返回正确屏名与组件，不将加载失败的空白画布保存。
- 原查询/数据源/图片/附件仍可达；同一数据截点的指标、甘特条目和筛选结果匹配。
- 原发布版本、链接和授权按现场清单逐项检查；本样本没有版本/授权记录，不能替代客户覆盖。
- 数据库内容对账、源码测试、正式包、运行容器、真实 Chrome 页面分别记录。
- 补齐失败时逐项对照旧版：原可用屏失败即阻塞放行；原本未绑定的草稿须保留并经业务负责人确认，不能为批次全绿而删除。未完成来源核验和受控加工前不恢复调度。

备份、PG 数值属主修复、六项数据密钥迁移与冷恢复步骤见 [PG 跨机演练手册](PG-COPY-REHEARSAL-20261020.md)。同 tag 镜像必须在构建/加载新镜像前归档实际 ID，并保留正式引用映射。
