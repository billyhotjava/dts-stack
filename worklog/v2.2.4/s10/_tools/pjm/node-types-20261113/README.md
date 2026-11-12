# 项目节点类型应急补数与模型更新（2026-11-13）

最新六类：一般节点、重要节点、重大节点、里程碑节点、临时增加节点、突击队节点。

新增临时增加节点（node_type_temporary）和突击队节点（node_type_task_force）。两类按独立类型处理，is_general/is_important/is_major/is_milestone 均为 false，severity_rank=0 表示暂未分级。它们计入总节点及“排除一般节点”的统计，不计入重要、重大、里程碑的专属数量。原有四类 ID、编码与分类规则保持不变。短名“临时增加”“突击队”也有映射。

## 现场应急：纯 Shell，无需 Python

将 patch-pjm-node-types.sh、patch-pjm-node-types.sql 放在同一个目录，root 执行：

```bash
cd /root/Downloads/20261113
sha256sum -c SHA256SUMS
bash patch-pjm-node-types.sh check
bash patch-pjm-node-types.sh apply
```

默认 check，只核对并报告待补行数，不修改业务数据。只有 apply 会补数并重算。数据库容器不唯一时，用 PG_CONTAINER=实际容器名 bash patch-pjm-node-types.sh check/apply 指定。固定处理该容器中的 biadmin.public。

前提：原四类 DIM 数据存在，维表、别名表及五个结果表已完成建表，ODS 已接入有效项目节点。表不存在、结构与 r3 不一致、ID/编码重复或映射冲突会停止。没有有效 ODS 数据或重算结果为空时也会停止，防止清空已有结果。应在没有该链路构建/接入作业的维护时间执行。

apply 在一个数据库事务内：
1. 补齐缺失的维表行和别名；已存在且一致的行跳过，不改原有类型或其他别名。
2. 按下列顺序更新五张结果表数据：biz_dwd_project_node_v2 → biz_dws_progress_monthly_v2 → biz_ads_progress_kpi_v2 → biz_ads_progress_derived_v2、biz_ads_composite_derived_v2。
3. 核对新增节点映射，成功才提交。任一步 SQL 失败，整笔回滚；重复执行不重复增加类型或别名，但会重新计算结果并刷新 etl_time。

计算 SQL 从 r6 指标修正源码编译结果提取，五份源 SQL 与当前仓库逐字校对。脚本保持原表 OID、结构与归属，不删表，不改 ODS，不修改平台模型、发布或构建历史。补完后刷新大屏查询，平台历史中的“最近构建结果”不会因此变成一次新构建记录。不做整库备份；事务提交后不提供自动撤销。

## 正式模型与后续构建

已同步修改两个当前模型项目：
- worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/
- services/dts-dbt/dbt_model/

各自修改 models/dwd/dim_node_type_v2.sql、models/dwd/dim_node_type_alias.sql、models/pm_schema_v2.yml，更新类型、映射和允许值。

当前 1107 版本的正式试算会给选择器加“+”，自动计算上游。**仅在页面取消勾选 DIM，仍不足以防止旧定义覆盖补数。** 应急脚本因此自行重算五表，不调用旧平台试算。使用旧模型包或旧部署调度再次构建，仍可能覆盖手工补数；恢复正常构建前先更新平台中的模型实现及相关调度部署。

更新包使用原 pm_analytics_v3 项目身份，不靠删除模型或更换项目名更新。导入时重新生成预览，核对更新范围与阻断信息，不执行本次以外的清库操作。新包中 manifest/catalog 必须通过正式 dbt 构建生成，不手工改 JSON。

## 验证记录

开发端 12 项真实 PostgreSQL 隔离测试通过：检查不写入、补数及五表重算、重复执行、ID/编码冲突、映射冲突、重复键、缺表、结构变化、末端 SQL 故障整笔回滚、空 ODS 保护、模型源文件同步和纯 Shell 入口。隔离库使用 r3 包真实构建和 CSV 测试数据，加入两种新类型验证关联与汇总。原表 OID、ODS 内容均保持不变。

GitNexus 对 dbt SQL 的影响分析为 UNKNOWN；实际通过 r3 manifest 依赖、源文件和上述真实 PostgreSQL 测试核对五个下游，未把图谱零调用方当作无影响。

尚未在真实业务库执行 apply，未做页面或客户现场验收。测试文件中的 Python 只用于开发端，不交付现场。

## r6 指标口径修正

按时完成率分母包括周期外完成；风险指数补计已变更的超期未完成节点；缺少必要子指标时健康度返回空值。
此应急入口仍只重算进度链路五表。质量、技术状态评分读取其现有结果；完整的新口径需要导入新包并构建相关模型。
大屏 SQL 必须同步更新；只重算表不会自动修改已保存的大屏。月度周期外完成不能直接累加为跨期指标。
